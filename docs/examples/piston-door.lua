-- A hidden door: a lever opens it, and it closes again when the lever is off.
-- lua piston-door.lua &
--
-- A sticky robotic piston holds the door's block: extend pushes it out into the doorway (closed),
-- retract pulls it back (open). The lever's signal comes in on a redstone card, whose read waits for
-- its next change. Neither device's actions are read, so the program listens to their events alone.
-- "front" is the face away from the piston's cable, so the program works however it's turned.
local devices = require("devices")

local LEVER = "west"   -- the face the lever's signal comes in on
local FACE = "front"   -- the piston's face that holds the door's block

local redstone = assert(devices.open("redstone0"))
local piston = assert(devices.open("actuator0"))
redstone.listen("events")
piston.listen("events")

while true do
  local open = redstone.get({LEVER})[LEVER].level > 0
  -- (open or closed already: true, and nothing moves)
  local done, why = piston[open and "retract" or "extend"](FACE)
  if not done then
    io.stderr:write("door: ", open and "open" or "close", ": ", tostring(why), "\n")
  end
  redstone.read()  -- waits until a signal changes
end
