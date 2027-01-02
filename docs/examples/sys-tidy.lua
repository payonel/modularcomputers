-- Lights a lamp on the computer's front while it runs, and puts it out however it's stopped: by Ctrl+C (SIGINT) or
-- by kill (SIGTERM). Without the handlers, either would end it where it is, and leave the lamp lit.
local sys = require("sys")

local LAMP = "front"

local stopped = nil
local function stop(signal) -- (small: it only says so, and the program acts on it)
  stopped = signal
end
sys.signal("SIGINT", stop)
sys.signal("SIGTERM", stop)

local card = assert(sys.open("/dev/redstone0", "w")) -- open only to write: it's given no results to read
assert(sys.ioctl(card, "set", {[LAMP] = {powered = 15}}))
print("lit: Ctrl+C puts it out")
while not stopped do
  sys.sleep(60) -- (a signal ends it at once: nil, and EINTR)
end
assert(sys.ioctl(card, "set", {[LAMP] = {powered = 0}}))
print("stopped by " .. stopped)
