-- Layer 3, the devices library: when the lever on the computer's west side flips, the lamp on its
-- east side follows. The same card, through the same file, but as a table of its methods: open it
-- by its name (waiting for one to come, if none's on the bus yet), call its methods as functions,
-- and read its queues with its read, which waits for the next item. It listens to the card's events
-- alone (what the world changed), as it never reads how its sets went. Less to write, nothing hidden:
-- each call is the file's ioctl.
local devices = require("devices")

local LEVER = "west"
local LAMP = "east"
local ON = 15

local card = assert(devices.open(devices.wait("redstone"))) -- the first redstone card, when there is one
card.listen("events")
print("watching the lever")
io.stdout:flush()
while true do
  local change = card.read() -- its next change, waiting for one
  if change.face == LEVER then
    local on = change.level > 0
    card.set({[LAMP] = {powered = on and ON or 0}})
    print("lever " .. (on and "on" or "off"))
    io.stdout:flush()
  end
end
