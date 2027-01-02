-- A door that opens when a button on the right face is pressed, and closes by itself once nothing
-- has changed for a few seconds (a pressure plate or a button held keeps it open).
--
-- The door (an iron door, a piston) is on the front face. The card's get reads the button, its set
-- powers the door, and its events say when a signal changes: event waits for the next thing that
-- happens on the card, for only so long when it's given a time.
local devices = require("devices")

local BUTTON = "right"
local DOOR = "front"
local HOLD = 3 -- seconds the door stays open after the last change

local card = assert(devices.open("redstone0"))

local function pressed()
  return card.get({BUTTON})[BUTTON].level > 0
end

local function door(strength)
  card.wait(card.set({[DOOR] = {powered = strength}})) -- (done: its result read)
end

door(0)
while true do
  if pressed() then
    door(15)
    while card.event(HOLD) or pressed() do -- (each change, the button let go too, starts the wait again)
    end
    door(0)
  end
  card.event() -- waits until something happens on the card
end
