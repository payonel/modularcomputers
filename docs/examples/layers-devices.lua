-- Layer 3, the devices library: when the lever on the computer's right side flips, the lamp on its
-- left side follows. The same card, through the same file, but as a table of its methods: open it
-- by its name (waiting for one to come, if none's on the bus yet), call its methods as functions,
-- and take what happens on it with its event, which waits for the next thing. How its own sets went
-- comes too, each item's event saying what it is, so it looks for the changes.
local devices = require("devices")

local LEVER = "right"
local LAMP = "left"
local ON = 15

local card = assert(devices.open(devices.wait("redstone"))) -- the first redstone card, when there is one
print("watching the lever")
io.stdout:flush()
while true do
  local change = card.event() -- the next thing that happens on it, waiting for it
  if change.event == "change" and change.face == LEVER then
    local on = change.level > 0
    card.set({[LAMP] = {powered = on and ON or 0}})
    print("lever " .. (on and "on" or "off"))
    io.stdout:flush()
  end
end
