-- Layer 2, mcos's sys: when the lever on the computer's west side flips, the lamp on its east side
-- follows. In mcos a program never calls the board: the kernel owns the card, and the program
-- reaches it through its file, /dev/redstone0, whose ioctls are the card's own methods ("set"
-- sets its output) and two of the kernel's: "next" takes the next item of the card's queues, waiting
-- for one, and "subscribe" says which queues the file is given. This program wants only the world's
-- changes (events), not how its sets went (actions), so it subscribes to those alone: a file given
-- actions must take them, as the card waits rather than lose one.
local sys = require("sys")

local LEVER = "west"
local LAMP = "east"
local ON = 15

local fd = assert(sys.open("/dev/redstone0"))
assert(sys.ioctl(fd, "subscribe", "events"))
print("watching the lever")
io.stdout:flush()
while true do
  local change = assert(sys.ioctl(fd, "next")) -- waits for the card's next change
  if change.face == LEVER then
    local on = change.level > 0
    assert(sys.ioctl(fd, "set", {[LAMP] = {powered = on and ON or 0}}))
    print("lever " .. (on and "on" or "off"))
    io.stdout:flush()
  end
end
