-- devices: the bus's devices, for programs (OpenComputers' component library's place, done mcos's
-- way): what's on the bus, a device as a table of its methods, and waiting for one to come. All in
-- user space, on what any program can reach: /dev (a device's file, whose ioctls are its methods),
-- /sys/class (what each device is, its methods' descriptions) and inotify (/dev's names coming and
-- going). The kernel has no devices library: this is one program's convenience, as libudev is.
-- What a device's ioctls answer at once, its table's calls wait for (the user's: a wrapper waits, and who
-- wants not to goes to the ioctl): a command, till the device can take it; a read, for an item; a sync,
-- till it's idle. Each blocks the thread that calls it, only it.
--
--   local devices = require("devices")
--   for _, device in ipairs(devices.list("robotics")) do print(device.name) end
--   local robot = assert(devices.open("robotics0"))
--   robot.walk(3)                                   -- the device's walk, once it can take it
--   for name, method in pairs(robot) do print(name, method) end   -- each its description
--   local name = devices.wait("charger", 10)        -- the first charger, waiting up to 10 s for one
--   local done = robot.read("actions")              -- the next result: its walk's, waiting for it
--   local item = devices.event(robot, 5)            -- the next item of any of its queues, for 5 s
--   robot.listen("events")                          -- only what the world does from now on
--   devices.sync(robot)                             -- waits until it's idle: its walk done
local sys = require("sys")
local fs = require("fs")

local devices = {}

local CLASS = "/sys/class"

-- A small file's text, or nil.
local function slurp(path)
  local file = io.open(path)
  if not file then
    return nil
  end
  local text = file:read("a")
  file:close()
  return text
end

-- devices.list([type]): the devices on the bus (of that type), {name, type} each, by name.
function devices.list(kind)
  local found = {}
  for _, class in ipairs(fs.list(CLASS) or {}) do
    if not kind or class.name == kind then
      for _, device in ipairs(fs.list(CLASS .. "/" .. class.name) or {}) do
        found[#found + 1] = {name = device.name, type = class.name}
      end
    end
  end
  table.sort(found, function(a, b)
    return a.name < b.name
  end)
  return found
end

-- The type of the device named 'name', or nil when there's none.
local function typeof(name)
  for _, device in ipairs(devices.list()) do
    if device.name == name then
      return device.type
    end
  end
end

-- What each opened device is: its name, type, id and file, kept beside it (its table holds only methods).
local about = setmetatable({}, {__mode = "k"})

-- The stops this program gave, so that one ends its threads waiting to give that device a command: how
-- many in all, and by device id, which its last was.
local stops = {count = 0, last = {}}

-- A command given to a device (an ioctl on its file), waiting while it can't take it (EBUSY: another
-- runs, a field holds it, or its results wait to be read), till a stop of it, or of the one it waits on.
local function give(self, ...)
  local since = stops.count
  if self.name == "stop" then
    stops.count = stops.count + 1 -- (counted first: the threads it ends may run before its answer comes)
    stops.last[self.id] = stops.count
  end
  while true do
    local answer = table.pack(sys.ioctl(self.fd, self.name, ...))
    if answer[1] ~= nil or answer[3] ~= "EBUSY" then
      return table.unpack(answer, 1, answer.n)
    end
    local ready, why, errno = sys.poll({[self.fd] = {OUT = true}})
    if not ready then
      return nil, why, errno
    elseif (stops.last[self.id] or 0) > since or (stops.last[answer[4].id] or 0) > since then
      return nil, "stopped", "ECANCELED"
    end
  end
end

-- The next item of a queue of an open device's file, or of any it listens to (nil), waiting for one; with
-- a deadline (by sys.uptime), nil and "timed out" past it. Another thread may take what came: it waits on.
local function take(fd, deadline, queue, n)
  while true do
    local answer = table.pack(sys.ioctl(fd, "read", queue, n))
    if answer[1] ~= nil or answer[2] ~= nil then
      return table.unpack(answer, 1, answer.n)
    end
    local left = deadline and math.max(0, deadline - sys.uptime())
    local ready, why, errno = sys.poll({[fd] = {PRI = true, queues = queue and {queue}}}, left)
    if not ready then
      return nil, why, errno
    elseif not next(ready) then
      return nil, "timed out"
    end
  end
end

-- Whether a device takes commands: a queue of its is lossless, its results'.
local function commanded(self)
  for _, queue in ipairs(fs.list(self.base .. "/queues") or {}) do
    if slurp(self.base .. "/queues/" .. queue.name .. "/lossless") == "true\n" then
      return true
    end
  end
  return false
end

-- Waits until a device is idle: its sync, asked again once it can take a command; or, for one that
-- takes none (a sound card), at each news of its. That comes through a file of its own, so none is taken
-- from the device's readers.
local function sync(self)
  local done, why, errno, failure = sys.ioctl(self.fd, self.name)
  if done ~= false then
    return done, why, errno, failure
  end
  local news <close> = setmetatable({}, {__close = function(file)
    if file.fd then
      sys.close(file.fd)
    end
  end})
  if not commanded(self) then
    news.fd, why, errno = sys.open("/dev/" .. self.device)
    if not news.fd then
      return nil, why, errno
    end
  end
  while true do
    done, why, errno, failure = sys.ioctl(self.fd, self.name) -- (after the open: an end since is news)
    if done ~= false then
      return done, why, errno, failure
    end
    local came
    if news.fd then
      came, why, errno, failure = take(news.fd)
    else
      came, why, errno = sys.poll({[self.fd] = {OUT = true}})
    end
    if came == nil then
      return nil, why, errno, failure
    end
  end
end

-- A device's method: calling it calls the device's (its answer, or nil and why), waiting as the
-- wrappers above do; tostring gives its description, from /sys (OpenComputers' methods printed theirs).
local Method = {}
Method.__index = Method

function Method.__call(self, ...)
  if self.queued and self.name == "read" and type((...)) ~= "number" then -- (a number first: a raw disk's own read)
    return take(self.fd, nil, ...)
  elseif self.queued and self.name == "sync" then
    return sync(self)
  end
  return give(self, ...)
end

function Method.__tostring(self)
  return self.doc
end

-- What a device with queues has besides its methods: its file's two calls of the kernel's.
local QUEUE_CALLS = {
  read = "read([queue[, n]])\n    the next item of a queue of its, or of any it listens to, in the order they\n    came (seq); waits for one. Of a queue of bytes, at most n of them",
  listen = "listen([queue, ...])\n    the queues it reads from now on; all of them, when none are named",
}

-- devices.open(name): the device (robotics0, or /dev/robotics0) as a table of its methods, each
-- called as a function (robot.walk(3)), and pairs over it lists them. Nil and why when there's no
-- such device. Its file stays open until devices.close.
function devices.open(name)
  name = name:match("([^/]+)$") or name
  local kind = typeof(name)
  if not kind then
    return nil, "no such device: " .. name
  end
  local fd, why = sys.open("/dev/" .. name, "r")
  if not fd then
    return nil, why
  end
  local base = CLASS .. "/" .. kind .. "/" .. name
  local device, id = {}, (slurp(base .. "/id") or ""):gsub("\n$", "")
  local queued = fs.list(base .. "/queues") ~= nil
  local function add(method, doc)
    device[method] = setmetatable({fd = fd, name = method, doc = doc, id = id, device = name, base = base, queued = queued}, Method)
  end
  for _, method in ipairs(fs.list(base .. "/methods") or {}) do
    add(method.name, (slurp(base .. "/methods/" .. method.name) or method.name .. "()"):gsub("\n$", ""), nil)
  end
  if queued then -- (the kernel's own ioctls on its file, for one with queues; see sys-api)
    for method, doc in pairs(QUEUE_CALLS) do
      if not device[method] then
        add(method, doc)
      end
    end
  end
  about[device] = {name = name, type = kind, fd = fd, id = id}
  return device
end

-- devices.info(device): what a device is: an opened one, or one by its name (operator0, or
-- /dev/operator0): {name, type, id, path, label, methods, fd}, every field always there, as a
-- device's answers are: path its slot ("" when it's cabled), label ("" when it has none), methods
-- their names, fd an opened one's descriptor (-1 when it isn't open). Nil and why when there's no
-- such device.
function devices.info(device)
  local opened = type(device) == "table" and about[device]
  local name = opened and opened.name or type(device) == "string" and (device:match("([^/]+)$") or device)
  local kind = name and typeof(name)
  if not kind then
    return nil, "no such device: " .. tostring(name or device)
  end
  local base = CLASS .. "/" .. kind .. "/" .. name
  local function attribute(key)
    local value = (slurp(base .. "/" .. key) or "-"):gsub("\n$", "")
    return value ~= "-" and value or ""
  end
  local info = {name = name, type = kind, id = attribute("id"), path = attribute("path"), label = attribute("label"), methods = {},
    fd = opened and opened.fd or -1}
  for i, method in ipairs(fs.list(base .. "/methods") or {}) do
    info.methods[i] = method.name
  end
  return info
end

-- devices.close(device): closes its file.
function devices.close(device)
  local info = about[device]
  if info then
    sys.close(info.fd)
    about[device] = nil
  end
  return true
end

-- devices.wait(what[, seconds]): the name of the first device that is, or comes onto the bus, of
-- type 'what' or named 'what' (as OpenComputers' component_added, but a device already there
-- counts: no race between looking and waiting). It watches /dev with inotify and polls it; nil and
-- "timed out" when 'seconds' pass first.
function devices.wait(what, seconds)
  local watch = sys.inotify()
  sys.watch(watch, "/dev") -- (watching before looking: one coming meanwhile isn't missed)
  local function found()
    for _, device in ipairs(devices.list()) do
      if device.type == what or device.name == what then
        return device.name
      end
    end
  end
  local deadline = seconds and sys.uptime() + seconds
  local name = found()
  while not name do
    local left = deadline and deadline - sys.uptime()
    if left and left <= 0 then
      sys.close(watch)
      return nil, "timed out"
    end
    local ready = sys.poll({[watch] = {IN = true}}, left)
    if ready[watch] then
      sys.read(watch, 4096) -- (what came: whatever it was, look again)
      name = found()
    end
  end
  sys.close(watch)
  return name
end

-- devices.event(device[, seconds]): the next item of the queues an opened device listens to (a
-- result, an event), waiting for one if none waits; with seconds, nil and "timed out" after that long.
function devices.event(device, seconds)
  local opened = about[device]
  if not opened or not device.listen then
    return nil, "not an opened device with queues"
  end
  return take(opened.fd, seconds and sys.uptime() + seconds)
end

-- devices.sync(device): waits until an opened device is idle, no action of its own under
-- way (the user's: its sync method, device.sync()): true once it is, or nil and why the
-- wait failed (the device gone). It says nothing of how the actions went, and reads none of the
-- device's queues: how each went is its result, read as any item (ok, or why not).
function devices.sync(device)
  if not about[device] or not device.sync then
    return nil, "not an opened device with a queue"
  end
  return device.sync()
end

return devices
