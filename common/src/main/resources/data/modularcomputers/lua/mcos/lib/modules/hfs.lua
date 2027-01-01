-- hfs: the filesystem driver for a disk in hfs mode (the disk serves its files itself, as 9P: the
-- driver only passes calls on, and waits where the disk doesn't: a file's close is an action of it, its
-- result in the file's own queue). Returns a constructor: hfs(address) is the filesystem on that disk.
local k, vfs = ...

local fail = vfs.fail

-- What the disk's failures mean, as errnos: by their shape, a why and the field that tells them apart
-- (field, then its values' errnos; true: any value).
local SHAPES = {
  not_found = {"kind", {file = "ENOENT", device = "ENODEV"}},
  limit = {"of", {open_files = "EMFILE", disk = "ENOSPC", link = "ENAMETOOLONG", memory = "ENOMEM"}},
  bad_argument = {"argument", true, "EINVAL"},
  bad_state = {"expected", {absent = "EEXIST", empty = "ENOTEMPTY", file = "EISDIR", not_root = "EBUSY",
    link = "EINVAL", outside_source = "EINVAL", open = "EBADF", readable = "EBADF", writable = "EBADF"}},
  denied = {"reason", {raw_disk = "ENODEV", read_only = "EROFS"}},
  fault = {"condition", {io_error = "EIO", internal_error = "EIO"}},
}

-- A disk call's failure (k.invoke's: always the board's table) as an errno, or a link to follow.
local function failed(_, failure)
  if failure.why == "symbolic_link" then
    return nil, {at = failure.at, target = failure.target}, "REPARSE" -- (the VFS goes on from it)
  end
  local shape = SHAPES[failure.why]
  if shape then
    local errno = shape[2] == true and shape[3] or shape[2][failure[shape[1]]]
    return fail(errno or "EIO")
  end
  return fail("EIO")
end

-- A device call: its values, or the failure as an errno.
local function call(target, method, ...)
  local result = table.pack(k.invoke(target, method, ...))
  if not result[1] then
    return failed(result[2], result[3])
  end
  return table.unpack(result, 2, result.n)
end

-- A call answered with nothing but success: true, or the failure.
local function done(_, why, errno)
  if why then
    return nil, why, errno
  end
  return true
end

local fs = {}
fs.__index = fs

-- An open file. Its last close waits till the disk has committed what was written (flush: the kernel
-- calls it first, its descriptor still open), and says why when it couldn't: what was written is gone then,
-- as the descriptor is. One only read has nothing to wait for.
local function file(handle, written)
  local closing = false -- its close is given to the disk
  return {
    type = "file",
    read = function(self, n)
      local ok, data, failure = k.invoke(handle, "read", math.min(n, k.READ_SIZE))
      if not ok then
        return failed(data, failure)
      end
      return data or ""
    end,
    write = function(self, data)
      local ok, why, failure = k.invoke(handle, "write", data)
      if not ok then
        return failed(why, failure)
      end
      return #data
    end,
    seek = function(self, whence, offset)
      return call(handle, "seek", whence, offset)
    end,
    flush = written and function(self)
      if not closing then
        local ok, why, failure = k.invoke(handle, "close")
        if not ok then
          return failed(why, failure)
        end
        closing = true
      end
      local ok, result, failure = k.read(handle, "actions")
      if not ok then
        return failed(result, failure)
      elseif result == nil then
        k.listen(handle, "actions")
        return k.BLOCK
      elseif not result.ok then
        return failed(result.why, result)
      end
      return true
    end,
    close = function(self)
      if not closing then
        closing = true
        return done(call(handle, "close")) -- (only read; or its process was killed, and nobody waits)
      end
      return true
    end,
  }
end

function fs:open(path, mode)
  local handle, why, errno = call(self.address, "open", path, mode)
  if not handle then
    return nil, why, errno
  end
  return file(handle, mode ~= "r")
end

function fs:stat(path, nofollow)
  local st, why, errno = call(self.address, "stat", path, nofollow or nil)
  if st == nil then
    if why then
      return nil, why, errno
    end
    return fail("ENOENT")
  end
  return {type = st.type, size = st.size, modified = st.modified, target = st.target}
end

function fs:list(path)
  return call(self.address, "list", path, true)
end

-- mkdir(path), remove(path), rename(from, to), symlink(target, path): the disk's own.
for _, method in ipairs({"mkdir", "remove", "rename", "symlink"}) do
  fs[method] = function(self, ...)
    return done(call(self.address, method, ...))
  end
end

function fs:statfs()
  local size = call(self.address, "getCapacity")
  local used = call(self.address, "getUsed")
  return {type = "hfs", size = size or 0, used = used or 0}
end

return function(address)
  return setmetatable({address = address, type = "hfs"}, fs)
end
