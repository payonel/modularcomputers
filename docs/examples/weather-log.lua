-- Keep a diary of the weather: each change the weather sensor reports is appended to a log with the
-- world's time ("Day 4 11:20:00 rain"), so `cat /home/weather.log` shows a world's history.
--
-- The sensor's event waits until the weather changes, which may be a long while. A first line notes the
-- weather when the program started (the sensor's getWeather), since that is not a change.
local devices = require("devices")

local LOG = "/home/weather.log"

local sensor = assert(devices.open("weather0"))

local function note(text)
  local log = assert(io.open(LOG, "a"))
  log:write(os.date("%c"), " ", text, "\n")
  log:close() -- (on the disk at once)
end

note(sensor.getWeather() .. " (started)")
while true do
  note(assert(sensor.event()).new) -- (rain, say)
end
