-- Sound an alarm (a redstone signal on the north face) whenever the motion sensor sees something move.
--
-- The sensor's event waits until something moves, so the loop below is a plain while loop, with no
-- event.pull and no yield.
local devices = require("devices")
local sys = require("sys")

local ALARM = "north"
local PULSE = 1  -- seconds the alarm stays on

local motion = assert(devices.open("motion0"))
local card = assert(devices.open("redstone0"))

while true do
  local seen = assert(motion.event()) -- waits until something moves
  print(seen.name .. " " .. seen.at.forward .. " forward, " .. seen.at.right .. " right, " .. seen.at.up .. " up")
  card.wait(card.set({[ALARM] = {powered = 15}})) -- (and waits until it's set)
  sys.sleep(PULSE)
  card.wait(card.set({[ALARM] = {powered = 0}}))
end
