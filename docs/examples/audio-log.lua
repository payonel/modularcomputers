-- Log the sounds of a base's doors, chests and broken blocks: each sound the audio sensor hears
-- whose id matches one of WATCH is appended to a log with the world's time and where it came from
-- ("Day 2 14:03:10 minecraft:block.chest.open 2.5 0.0 -1.5").
--
-- The sensor's event waits until a sound is heard. The log is opened and closed for each line, so it is on
-- the disk at once (a disk's file shows its writes at close).
local devices = require("devices")

local LOG = "/home/sounds.log"
local WATCH = {               -- Lua patterns over a sound's id
  "door%.",                   -- any door or trapdoor opening or closing
  "^minecraft:block%.chest%.",
  "^minecraft:block%.barrel%.",
  "%.break$",                 -- a block broken
}

local function watched(sound)
  for _, pattern in ipairs(WATCH) do
    if sound:find(pattern) then
      return true
    end
  end
  return false
end

local function note(...)
  local log = assert(io.open(LOG, "a"))
  log:write(os.date("%c"), " ", table.concat({...}, " "), "\n")
  log:close()
end

local sensor = assert(devices.open("hearing0"))
while true do
  local heard = assert(sensor.event())
  if heard.lost then -- (more came at once than the sensor holds)
    note("lost", heard.lost)
  end
  if watched(heard.name) then
    note(heard.name, heard.at.forward, heard.at.right, heard.at.up)
  end
end
