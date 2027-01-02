-- inotify: file change notices, as Linux's inotify(7), loaded at the first sys.inotify() (nothing of
-- it is in memory until then). An instance is an open file: watch(path) adds a path, a read gives a
-- notice a line, "EVENT path", Linux's names: CREATE, MODIFY, DELETE, MOVED_FROM and MOVED_TO (a
-- rename: one each), and OVERFLOW (no path: notices were dropped, or a disk was formatted: look
-- again). It's ready to poll (IN) while one waits. Watching a directory reports its entries too.
--
-- The notices come from where the changes are made (user design, 2026-10-21: a device reports every
-- change to its state): a disk reports its own, in its own paths (its 'events'), which this turns
-- into full paths by where it's mounted; tmpfs, the kernel's own memory, reports through k.changed.
-- A battery's charge is a change too (Linux says it by udev): MODIFY of its capacity, in
-- /sys/class/power_supply, at each mark it reaches, as the board's "power" tells it.
-- Paths are watched, not files (Linux follows a file across a rename), and a change made on a
-- disk's host, outside any computer, isn't seen.
local k, vfs = ...

local instances = {} -- open instances: {watches = {path = true}, queue = {lines by number, first..last}, first, last}
local MAX_QUEUED_EVENTS = 16384 -- notices an instance holds unread; past it they're dropped, and OVERFLOW says so, once (Linux's)
local OVERFLOW = "OVERFLOW"
-- Linux's names for the changes devices and tmpfs report.
local NAMES = {create = "CREATE", modify = "MODIFY", remove = "DELETE"}

-- Whether a watch on 'watched' sees a change to 'path': the path itself, or an entry right in it.
local function sees(watched, path)
  return path == watched or path:match("^(.*)/[^/]+$") == (watched == "/" and "" or watched)
end

-- A notice into an instance's queue, or OVERFLOW in its place once it's full.
local function add(instance, line)
  if instance.last - instance.first + 1 >= MAX_QUEUED_EVENTS then
    line = OVERFLOW .. "\n"
    if instance.queue[instance.last] == line then
      return
    end
  end
  instance.last = instance.last + 1
  instance.queue[instance.last] = line
end

-- A notice, to every instance watching its path (OVERFLOW, to all).
local function deliver(name, path)
  for instance in pairs(instances) do
    for watched in pairs(instance.watches) do
      if not path or sees(watched, path) then
        add(instance, name .. (path and " " .. path or "") .. "\n")
        break
      end
    end
  end
end

-- A change as notices (a rename: two; a format: everything changed).
local function changed(path, event, from)
  if event == "rename" then
    deliver("MOVED_FROM", from)
    deliver("MOVED_TO", path)
  elseif NAMES[event] then
    deliver(NAMES[event], path)
  else
    deliver(OVERFLOW)
  end
end
k.changed = changed -- (tmpfs's, and any other the kernel makes itself)

local function join(mount, path)
  return path and (mount == "/" and path or path == "/" and mount or mount .. path)
end

local EVENTS = "events" -- a disk's queue of its changes
local reading = {} -- by a mounted disk's address: its reader (devfs's: a program with the disk's file open sees them too)

-- The disk at an address (its slot's path, or its id), as the kernel knows it.
local function disk(address)
  for _, device in ipairs(k.devices.list) do
    if device.id == address or device.path == address then
      return device
    end
  end
end

-- The disks' reports, taken: each mounted disk's, as full paths, from its first pump on. A disk with
-- none raises its interrupt when it has one: the kernel listens (a read or poll waiting on an instance).
local function pump()
  for _, mount in ipairs(vfs.mounts) do
    local address = mount.fs.type == "hfs" and mount.fs.address
    if address and not reading[address] then
      local device = disk(address)
      reading[address] = device and k.join(device, EVENTS)
    end
    while address and reading[address] do
      local got, change = k.nextitem(reading[address], EVENTS)
      if not got then
        if got == nil then
          k.leave(reading[address]) -- (the disk's gone: joined again if it's back)
          reading[address] = nil
        end
        break -- (k.nextitem listens for the next)
      end
      if change.lost then
        deliver(OVERFLOW)
      end
      changed(join(mount.path, change.path), change.event, join(mount.path, change.from))
    end
  end
end

local POWER, SUPPLIES = "power", "/sys/class/power_supply"
local powered = false -- whether a battery's file is watched: its events are read from then on

-- The batteries' news, taken, while one of their files is watched (k.take listens for the next).
local function pumppower()
  while powered do
    local ok, item = k.take(POWER, EVENTS)
    if not ok or not item then
      return
    elseif item.lost then
      deliver(OVERFLOW)
    end
    deliver("MODIFY", SUPPLIES .. "/BAT" .. item.bay .. "/capacity")
  end
end

local inotify = {}

-- A new instance, an open file. The disks' reports from before it are none of its: they're no news.
function inotify.open()
  pump() -- (the disks are read from here on; what came before goes to the instances already open)
  local instance = {type = "inotify", watches = {}, queue = {}, first = 1, last = 0}
  instances[instance] = true
  function instance.events()
    pump()
    pumppower()
    return {IN = instance.first <= instance.last}
  end
  function instance.read(self, n)
    pump()
    pumppower()
    local line = instance.queue[instance.first]
    if not line then
      return k.BLOCK
    end
    instance.queue[instance.first] = nil
    instance.first = instance.first + 1
    return line
  end
  function instance.close()
    instances[instance] = nil
    if not next(instances) then
      powered = false
      for address, reader in pairs(reading) do
        k.leave(reader) -- (nobody watches: the disks keep their reports)
        reading[address] = nil
      end
    end
    return true
  end
  return instance
end

function inotify.watch(instance, path)
  if not powered and path:sub(1, #SUPPLIES) == SUPPLIES then
    while select(2, k.read(POWER, EVENTS)) do
      -- (what came before is none of its news)
    end
    powered = true
  end
  instance.watches[path] = true
  return true
end

return inotify
