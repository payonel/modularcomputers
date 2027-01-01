-- Layer 2, mcos's sys: when the lever on the computer's west side flips, the lamp on its east side
-- follows. In mcos a program never calls the board: the kernel owns the card, and the program
-- reaches it through its file, /dev/redstone0. The file's ioctls are the card's own methods ("set"
-- sets its output) and two of the kernel's: "read" takes the next item of the card's queues, and
-- "listen" says which queues the file reads. An ioctl never waits: "read" gives nil when nothing is
-- there, and sys.poll waits until something is (PRI). This program wants only the world's
-- changes (events), not how its sets went (actions), so it listens to those alone: a file that
-- listens to actions must read them, as the card waits rather than lose one. (The file's text is the
-- card too: cat it for a line a face, or echo "set east 15" into it: set's call, by its name.)
local sys = require("sys")

local LEVER = "west"
local LAMP = "east"
local ON = 15

local fd = assert(sys.open("/dev/redstone0"))
assert(sys.ioctl(fd, "listen", "events"))
print("watching the lever")
io.stdout:flush()
while true do
  sys.poll({[fd] = {PRI = true}}) -- blocks until the card has an item
  local change = sys.ioctl(fd, "read") -- its next change
  if change and change.face == LEVER then
    local on = change.level > 0
    sys.ioctl(fd, "set", {[LAMP] = {powered = on and ON or 0}})
    print("lever " .. (on and "on" or "off"))
    io.stdout:flush()
  end
end
