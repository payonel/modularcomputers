-- Copy the signal coming in on the right face out of the left face, and keep doing it.
--
-- The card's get says each face's signal: its level there, and how much of it is this card's own. Its
-- event waits for the next thing that happens on it, so the program uses no time while nothing does.
local devices = require("devices")

local FROM = "right"
local TO = "left"

local card = assert(devices.open("redstone0"))

local last = -1
while true do
  local now = card.get({FROM})[FROM].level
  if now ~= last then
    card.set({[TO] = {powered = now}})
    last = now
  end
  card.event() -- waits until something happens: a signal changed (or a set done)
end
