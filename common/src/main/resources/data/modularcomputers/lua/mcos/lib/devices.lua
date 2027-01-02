-- devices: the bus's devices, for programs (OpenComputers' component library's place, done mcos's
-- way): what's on the bus, a device as a table of its methods, and waiting for one to come. All in
-- user space, on what any program can reach: /dev (a device's file, whose ioctls are its methods),
-- /sys/class (what each device is, its methods' descriptions) and inotify (/dev's names coming and
-- going). The kernel has no devices library: this is one program's convenience, as libudev is.
-- A call waits: a command, till the device can take it; wait, for how one went; event, for the next thing
-- that happens; sync, till it's idle. Each blocks the thread that calls it, only it. Nothing is kept here:
-- each open has its own file, which the kernel gives its own copy of everything.
--
--   local devices = require("devices")
--   for _, device in ipairs(devices.list("robotics")) do print(device.name) end
--   local robot = assert(devices.open("robotics0"))
--   local sid = robot.walk(3)                       -- the device's walk, once it can take it: its number
--   local ret = robot.wait(sid)                     -- how it went: ret.ok, or ret.why
--   local item = robot.event()                      -- the next thing that happens on it, waiting for it
--   local item = robot.event(5)                     -- the same, for 5 s
--   for name, method in pairs(robot) do print(name, method) end   -- each its description
--   local name = devices.wait("charger", 10)        -- the first charger, waiting up to 10 s for one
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

-- What each opened device is: its name, type and file, kept beside it (its table holds only methods).
local about = setmetatable({}, {__mode = "k"})

-- A device's method: calling it is its file's ioctl (its answer, or nil and why); tostring gives its
-- description, from /sys (OpenComputers' methods printed theirs).
local Method = {}
Method.__index = Method

function Method.__call(self, ...)
  if self.call then
    return self.call(self.fd, ...)
  end
  return sys.ioctl(self.fd, self.name, ...)
end

function Method.__tostring(self)
  self.doc = self.doc or (slurp(self.path) or self.name .. "()"):gsub("\n$", "") -- (read the first time it's asked for)
  return self.doc
end

local ACTIONS = "actions" -- the queue a device's results come in

-- The file's next item (of one queue, or of any), within 'seconds' when given: nil and "timed out" after that.
local function take(fd, queue, seconds)
  if seconds then
    local ready, why, errno = sys.poll({[fd] = {PRI = true, queues = queue and {queue}}}, seconds)
    if not ready then
      return nil, why, errno
    elseif not next(ready) then
      return nil, "timed out"
    end
  end
  return sys.ioctl(fd, "next", queue)
end

-- device.event([seconds]): see its doc below.
local function event(fd, seconds)
  return take(fd, nil, seconds)
end

-- device.wait(sid[, seconds]): reads results until that action's. Those before it are read and gone. Given a
-- failed call's answer (nil, why...), it's the answer: robot.wait(robot.walk(3)).
local function wait(fd, sid, seconds, ...)
  if sid == nil then
    return nil, seconds, ...
  elseif math.type(sid) ~= "integer" then
    return nil, "not an action's number"
  end
  local deadline = seconds and sys.uptime() + seconds
  while true do
    local item, why, errno, failure = take(fd, ACTIONS, deadline and math.max(0, deadline - sys.uptime()))
    if not item then
      return nil, why, errno, failure
    elseif item.action >= sid then
      return item
    end
  end
end

local EVENT_DOC = "event([seconds])\n    the next thing that happens on it, how an action went included, in the order they came\n    (its event says what it is); waits for it, at most so long: nil and \"timed out\""
local WAIT_DOC = "wait(sid[, seconds])\n    how the action numbered sid (what its call answered) went: ok, or why not; waits for its\n    end, at most so long: nil and \"timed out\""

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
  local device = {}
  local function add(method, doc, call)
    device[method] = setmetatable({fd = fd, name = method, doc = doc, call = call, path = base .. "/methods/" .. method}, Method)
  end
  for _, method in ipairs(fs.list(base .. "/methods") or {}) do
    add(method.name)
  end
  for i, queue in ipairs(fs.list(base .. "/queues") or {}) do
    if i == 1 then
      add("event", EVENT_DOC, event)
    end
    if queue.name == ACTIONS then
      add("wait", WAIT_DOC, wait)
    end
  end
  about[device] = {name = name, type = kind, fd = fd}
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

-- devices.sync(device): waits until an opened device is idle, no action of its own under
-- way (the user's: its sync method, device.sync()): true once it is, or nil and why the
-- wait failed (the device gone). It says nothing of how the actions went, and takes none of the
-- device's items: how each went is its result, taken as any item (ok, or why not).
function devices.sync(device)
  if not about[device] or not device.sync then
    return nil, "not an opened device that takes commands"
  end
  return device.sync()
end

return devices
