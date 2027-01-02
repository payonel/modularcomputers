-- Do one Disk Station action, checking first that the disks it needs are in, and say how it went.
--
-- usage: lua disk-station-do.lua action [station]
--   action   format, wipe, clone, install or update
--   station  the station's name (default diskstation0)
--
-- The station's get says what's in its two docks, target and source. Each action is a method of its, which
-- answers its number once it has begun (or nil and why it can't); how it went is its result, in the
-- station's actions queue.
local devices = require("devices")

local ACTIONS = {format = true, wipe = true, clone = true, install = true, update = true}

local action, name = ...
if not ACTIONS[action] then
  io.stderr:write("usage: disk-station-do.lua format|wipe|clone|install|update [station]\n")
  os.exit(2)
end

local function die(...)
  io.stderr:write("disk-station-do: ", ...)
  io.stderr:write("\n")
  os.exit(1)
end

local station = assert(devices.open(name or "diskstation0"))
local before = station.get()
if not before.target then
  die("no disk in the target slot")
elseif action == "clone" then
  local source = before.source
  if not source then
    die("clone: no disk in the source slot")
  end
  local needed = source.mode == "raw" and source.capacity or source.used
  if needed > before.target.capacity then
    die("clone: the source needs ", needed, " bytes; the target holds ", before.target.capacity)
  end
elseif action == "update" and before.target.mode ~= "hfs" then
  die("update: the target is ", before.target.mode, ", not hfs: install instead")
end

local number, why = station[action]()
if not number then
  die(action, ": ", why)
end
local result
repeat
  result = assert(station.next("actions")) -- waits for one (another program's may come too)
until result.action == number
if not result.ok then
  die(action, ": ", result.why)
end

local after = station.get().target
print(string.format("%s: done; the target is now %s, %d of %d bytes used", action, after.mode, after.used, after.capacity))
