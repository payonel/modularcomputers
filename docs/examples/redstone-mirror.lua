-- Copy the signal coming in on the west face out of the east face, and keep doing it.
--
-- The card's get says each face's signal: its level there, and how much of it is this card's own. Its
-- read waits (it blocks, it does not yield) for its next change, so the program uses no time while
-- nothing happens.
local devices = require("devices")

local FROM = "west"
local TO = "east"

local card = assert(devices.open("redstone0"))
card.listen("events") -- (what the world changes, not how its sets went: this program doesn't read that)

local last = -1
while true do
  local now = card.get({FROM})[FROM].level
  if now ~= last then
    card.set({[TO] = {powered = now}})
    last = now
  end
  card.read() -- waits until a signal changes
end
