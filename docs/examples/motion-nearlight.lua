-- A light that grows brighter the closer something moves: four times a second, the redstone card's
-- up face is set from the nearest motion the sensor saw since the last look (15 right at the block,
-- fading to 0 at the sensor's range), and goes dark when nothing moved.
--
-- Each of the sensor's events is a table, its at holding its forward, right and up numbers, with no
-- text to parse. The sensor keeps its events (as many as its queue holds) while the program sleeps, so
-- a look takes all that came since the last: devices.event, given no time to wait, until there's none.
local sys = require("sys")
local devices = require("devices")

local LAMP = "up"
local RANGE = 8      -- the sensor's range, in blocks
local LOOK = 0.25    -- seconds between looks

local sensor = assert(devices.open("motion0"))
local card = assert(devices.open("redstone0"))
card.subscribe("events") -- (not how its sets went: this program doesn't take that)

-- The distance of the nearest event waiting, or nil if there are none.
local function nearest()
  local best
  local event = devices.event(sensor, 0)
  while event do
    local d = math.sqrt(event.at.forward ^ 2 + event.at.right ^ 2 + event.at.up ^ 2)
    if not best or d < best then
      best = d
    end
    event = devices.event(sensor, 0)
  end
  return best
end

local lit = -1
while true do
  local d = nearest()
  local strength = d and math.max(0, math.floor(15 * (1 - d / RANGE) + 0.5)) or 0
  if strength ~= lit then
    card.set({[LAMP] = {powered = strength}})
    lit = strength
  end
  sys.sleep(LOOK)
end
