-- Keep a log of the robots that come to a charging pad and leave it, and how full its buffer was.
--
--   lua charger-log.lua [log]   (run it with & to keep it going)
--
-- The pad's events say each coming and going (docked, undocked); its event waits for one, so the program
-- uses no time meanwhile. Its get says how it is now.
local devices = require("devices")

local LOG = arg[1] or "/home/charger.log"

local pad = assert(devices.open("charger0"))

while true do
  local event = assert(pad.event()) -- waits until a robot comes or goes
  local now = pad.get()
  local log = assert(io.open(LOG, "a"))
  log:write(event.event, " ", event.id, " (buffer ", now.buffer, "/", now.capacity, ")\n")
  log:close()
end
