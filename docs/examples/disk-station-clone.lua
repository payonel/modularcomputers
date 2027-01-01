-- Clone the source disk onto the target, through the station's methods, and report what was
-- copied.
--
-- usage: lua disk-station-clone.lua [station]     (default diskstation0)
--
-- "get" gives the slots as a table ({target = disk, source = disk}, each {tier, mode, used,
-- capacity, label}, an empty slot left out); "clone" makes the target a copy of the source, its
-- format and its files (their times kept), or refuses with nothing changed. An action answers its
-- number, and how it went is its result, in the station's "actions" queue. The source is only read: the
-- station is its write blocker.
local devices = require("devices")

local station = assert(devices.open(... or "diskstation0"))

local function describe(disk)
  return string.format("tier %d %s, %d of %d bytes used%s", disk.tier, disk.mode, disk.used, disk.capacity,
    disk.label ~= "" and (", labeled " .. disk.label) or "")
end

local slots = assert(station.get())
if not (slots.source and slots.target) then
  io.stderr:write("disk-station-clone: put a disk in both slots (", slots.source and "target" or "source", " is empty)\n")
  os.exit(1)
end
print("source: " .. describe(slots.source))
print("target: " .. describe(slots.target) .. " (everything on it will be gone)")

local number, why, _, failure = station.clone()
if number then
  local done
  repeat
    done = station.read("actions") -- waits for one (another program's may come too)
  until done.action == number
  if not done.ok then
    number, why, failure = nil, done.why, done
  end
end
if not number then
  -- (a fault's message is for a person: shown, never parsed; a limit says its most)
  local said = failure and (failure.message or failure.max and (failure.of .. " holds at most " .. failure.max .. " bytes"))
  io.stderr:write("disk-station-clone: ", why, said and (": " .. said) or "", "\n")
  os.exit(1)
end
slots = assert(station.get())
print("cloned: the target is " .. describe(slots.target))
