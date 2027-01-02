-- Layer 2, mcos's sys: when the lever on the computer's right side flips, the lamp on its left side
-- follows. In mcos a program never calls the board: the kernel owns the card, and the program
-- reaches it through its file, /dev/redstone0, whose ioctls are the card's own methods ("set"
-- sets its output) and one of the kernel's: "next" takes the next thing that happened on the card, waiting
-- for one. Its event says what it is: "change", a face the world changed, or "set", how a set went.
local sys = require("sys")

local LEVER = "right"
local LAMP = "left"
local ON = 15

local fd = assert(sys.open("/dev/redstone0"))
print("watching the lever")
io.stdout:flush()
while true do
  local item = assert(sys.ioctl(fd, "next")) -- waits for the next thing that happens on the card
  if item.event == "change" and item.face == LEVER then
    local on = item.level > 0
    assert(sys.ioctl(fd, "set", {[LAMP] = {powered = on and ON or 0}}))
    print("lever " .. (on and "on" or "off"))
    io.stdout:flush()
  end
end
