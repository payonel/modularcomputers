-- Close the roof while it rains: a sticky piston on the redstone card's up face pushes a roof
-- block over a crop field, or a skylight, while the weather sensor says rain, snow or thunder,
-- and pulls it back when it clears.
--
-- It asks the sensor for the weather now with its method, getWeather, then reads its file for each
-- change: a line of it waits until the weather changes.
local devices = require("devices")

local ROOF = "up"
local WET = {rain = true, snow = true, thunder = true}

local sensor = assert(io.open("/dev/weather0"))
local card = assert(devices.open("redstone0"))
card.listen("events") -- (not how its sets went: this program doesn't read that)

local function roof(weather)
  card.set({[ROOF] = {powered = WET[weather] and 15 or 0}})
end

roof(devices.open("weather0").getWeather())
for weather in sensor:lines() do
  if not weather:find("^lost ") then -- (a "lost n" line: the change after it says the weather)
    roof(weather)
  end
end
