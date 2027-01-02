-- Waits for whichever comes first: the lever on the computer's west side, a line typed, or the time running
-- out. One sys.poll waits for them all.
--
-- usage: lua sys-either.lua [SECONDS]
local sys = require("sys")

local LEVER = "west"
local STDIN = 0

local seconds = tonumber(arg[1]) or 10
local card = assert(sys.open("/dev/redstone0"))
sys.ioctl(card, "subscribe", "events") -- only what the world does

local deadline = sys.uptime() + seconds
while true do
  local left = math.max(0, deadline - sys.uptime())
  local ready = sys.poll({[card] = {PRI = true}, [STDIN] = {IN = true}}, left)
  if ready[card] then
    local change = assert(sys.ioctl(card, "next")) -- (it's there: this doesn't wait)
    if change.face == LEVER then
      print("the lever")
      break
    end
  elseif ready[STDIN] then
    sys.read(STDIN)
    print("a line")
    break
  elseif not next(ready) then
    print("nobody came")
    break
  end
end
