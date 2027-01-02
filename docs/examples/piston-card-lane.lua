-- Pushes the block in front of the robot down a lane, walking after it, until it won't move.
-- Usage: lua lane.lua [blocks]
local devices = require("devices")

local robot = assert(devices.open("robotics0"))
local piston = assert(devices.open("actuator0"))

local most = tonumber((...)) or 8
local pushed = 0
while pushed < most do
  local push = piston.wait(piston.push("front"))
  if not push.ok then
    print("stopped: " .. push.why)
    break
  end
  pushed = pushed + 1
  local walk = robot.wait(robot.walk(1))
  if not walk.ok then
    print("can't follow: " .. walk.why)
    break
  end
end
print("pushed it " .. pushed .. " blocks")
