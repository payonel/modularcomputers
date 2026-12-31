-- A light that grows brighter the closer something moves: four times a second, the redstone card's
-- up face is set from the nearest motion the sensor saw since the last look (15 right at the block,
-- fading to 0 at the sensor's range), and goes dark when nothing moved.
--
-- It reads the sensor's events queue through its file's read ioctl: each event is a table, its at
-- holding its forward, right and up numbers, with no text to parse. read waits for an event, so
-- sys.poll, given no time to wait, first says whether there is one. The sensor keeps its events (as
-- many as its queue holds) while the program sleeps, so a look takes all that came since the last.
-- The redstone card's file is open only to write: nothing reads its results, so nothing waits on them.
local sys = require("sys")

local LAMP = "up"
local RANGE = 8      -- the sensor's range, in blocks
local LOOK = 0.25    -- seconds between looks

local sensor = assert(sys.open("/dev/motion0"))
local waiting = {[sensor] = {PRI = true}}
local card = assert(sys.open("/dev/redstone0", "w"))

-- The distance of the nearest event waiting, or nil if there are none.
local function nearest()
  local best
  while next(sys.poll(waiting, 0)) do
    local event = assert(sys.ioctl(sensor, "read", "events"))
    local d = math.sqrt(event.at.forward ^ 2 + event.at.right ^ 2 + event.at.up ^ 2)
    if not best or d < best then
      best = d
    end
  end
  return best
end

local lit = -1
while true do
  local d = nearest()
  local strength = d and math.max(0, math.floor(15 * (1 - d / RANGE) + 0.5)) or 0
  if strength ~= lit then
    sys.ioctl(card, "set", {[LAMP] = {powered = strength}})
    lit = strength
  end
  sys.sleep(LOOK)
end
