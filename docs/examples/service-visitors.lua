-- visitors: a service that keeps a log of every creature the motion sensor sees, with the world's
-- date and time, a line each, in /home/visitors.log. It runs in the background as a service (rc
-- visitors start), and ends cleanly when stopped (rc sends SIGTERM).
local devices = require("devices")
local sys = require("sys")

local LOG = "/home/visitors.log"

local sensor = assert(devices.open("motion0"))

-- A line in the log. Opened and closed each time: a file on a disk shows what's written only once it's closed.
local function note(text)
  local log = assert(io.open(LOG, "a"))
  log:write(os.date("%c"), " ", text, "\n")
  log:close()
end

-- rc's stop: say so in the log, and end.
sys.signal("SIGTERM", function()
  note("stopped")
  os.exit(0)
end)

while true do
  local seen = assert(sensor.event()) -- waits until something moves
  note(seen.name) -- (minecraft:pig)
end
