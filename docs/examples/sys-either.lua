-- Waits for whichever comes first: the lever on the computer's right side, a line typed, or the time running
-- out. One sys.poll waits for them all.
--
-- usage: lua sys-either.lua [SECONDS]
local sys = require("sys")

local LEVER = "right"
local STDIN = 0

local seconds = tonumber(arg[1]) or 10
local card = assert(sys.open("/dev/redstone0"))

local deadline = sys.uptime() + seconds
while true do
  local left = math.max(0, deadline - sys.uptime())
  local ready = sys.poll({[card] = {PRI = true}, [STDIN] = {IN = true}}, left)
  if ready[card] then
    local item = assert(sys.ioctl(card, "next")) -- (it's there: this doesn't wait)
    if item.event == "change" and item.face == LEVER then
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
