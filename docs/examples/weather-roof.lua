-- Close the roof while it rains: a sticky piston on the redstone card's up face pushes a roof
-- block over a crop field, or a skylight, while the weather sensor says rain, snow or thunder,
-- and pulls it back when it clears.
--
-- It asks the sensor for the weather now with getWeather, then its event waits for each change.
local devices = require("devices")

local ROOF = "up"
local WET = {rain = true, snow = true, thunder = true}

local sensor = assert(devices.open("weather0"))
local card = assert(devices.open("redstone0"))

local function roof(weather)
  card.wait(card.set({[ROOF] = {powered = WET[weather] and 15 or 0}}))
end

roof(sensor.getWeather())
while true do
  roof(assert(sensor.event()).new) -- waits until the weather changes
end
