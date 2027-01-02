-- A hidden door: a lever opens it, and it closes again when the lever is off.
-- lua piston-door.lua &
--
-- A sticky robotic piston holds the door's block: extend pushes it out into the doorway (closed),
-- retract pulls it back (open). The lever's signal comes in on a redstone card, whose event waits
-- for the next thing that happens on it. Each move is waited for, whatever came of it.
-- "front" is the piston's face with the status panel: turn it to the doorway as you place it.
local devices = require("devices")

local LEVER = "right"   -- the face the lever's signal comes in on
local FACE = "front"   -- the piston's face that holds the door's block

local redstone = assert(devices.open("redstone0"))
local piston = assert(devices.open("actuator0"))

while true do
  local open = redstone.get({LEVER})[LEVER].level > 0
  -- (open or closed already: true, and nothing moves)
  local done, why = piston.wait(piston[open and "retract" or "extend"](FACE)) -- how it went, or nil and why it couldn't be given
  if not done then
    io.stderr:write("door: ", open and "open" or "close", ": ", tostring(why), "\n")
  end
  redstone.event()  -- waits until something happens on the card: a signal changes
end
