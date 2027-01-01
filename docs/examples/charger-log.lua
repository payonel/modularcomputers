-- Keep a log of the robots that come to a charging pad and leave it, and how full its buffer was.
--
--   lua charger-log.lua [log]   (run it with & to keep it going)
--
-- The pad's file says what it's doing ("charging <board id> 26400/26400"); its events (docked,
-- undocked) are read with its read, which waits for the next one, so the program uses no time
-- while nothing comes or goes.
local devices = require("devices")

local LOG = arg[1] or "/home/charger.log"

local pad = assert(devices.open("charger0"))

-- The pad's state now: its file's line.
local function state()
  local file = assert(io.open("/dev/charger0"))
  local line = file:read("l")
  file:close()
  return line
end

while true do
  local event = assert(pad.read("events")) -- waits until a robot comes or goes
  local text = event.event .. " " .. event.id
  local log = assert(io.open(LOG, "a"))
  log:write(text, " (", state(), ")\n")
  log:close()
end
