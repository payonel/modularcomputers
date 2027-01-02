-- Keep a log of everything a network card sends and takes, each frame timed, in a file.
--
-- The card's events are its traffic, one for each frame: send (to one card), broadcast (to all it
-- reaches) or arrived (one that came), with the other card's address, how far it is, the frame's bytes,
-- and ok, or why it was refused. The card's event waits for the next one, so the program uses no time
-- between frames. Each line is added to the log, and the log closed again, so what's logged is on the
-- disk at once (a file's writes reach the disk when it's closed).
--
-- usage: lua network-traffic.lua [log [card]]
local devices = require("devices")
local sys = require("sys")

local LOG = arg[1] or "/home/traffic.log"
local CARD = arg[2] or "network0"

local card = assert(devices.open(CARD))

-- How a frame went, in a word or two.
local function went(frame)
  if frame.event == "broadcast" then
    return frame.took .. " took it"
  end
  return frame.ok == false and frame.why or "taken"
end

while true do
  local frame = assert(card.event()) -- waits for a frame
  local other = frame.address or "broadcast"
  local log = assert(io.open(LOG, "a"))
  log:write(string.format("%10.2f %s %s %d %s\n", sys.time(), frame.event, other, frame.bytes, went(frame)))
  log:close()
end
