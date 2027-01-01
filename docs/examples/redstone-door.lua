-- A door that opens when a button on the west face is pressed, and closes by itself once nothing
-- has changed for a few seconds (a pressure plate or a button held keeps it open).
--
-- The door (an iron door, a piston) is on the north face. The card's get reads the button, its set
-- powers the door, and its events say when a signal changes: read waits for the next, devices.event
-- for only so long.
local devices = require("devices")

local BUTTON = "west"
local DOOR = "north"
local HOLD = 3 -- seconds the door stays open after the last change

local card = assert(devices.open("redstone0"))
card.listen("events") -- (not how its sets went: this program doesn't read that)

local function pressed()
  return card.get({BUTTON})[BUTTON].level > 0
end

local function door(strength)
  card.set({[DOOR] = {powered = strength}})
end

door(0)
while true do
  if pressed() then
    door(15)
    while devices.event(card, HOLD) or pressed() do -- (each change, the button let go too, starts the wait again)
    end
    door(0)
  end
  card.read() -- waits for the next change
end
