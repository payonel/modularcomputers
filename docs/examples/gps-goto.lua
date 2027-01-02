-- Walk a robot with a GPS card to a place in the world: lua gps-goto.lua <x> <y> <z>
--
-- The card says where the robot is and the way it faces; told that, the robot's own places are the
-- world's.
local devices = require("devices")

local x, y, z = tonumber(arg[1]), tonumber(arg[2]), tonumber(arg[3])
if not x or not y or not z then
  io.stderr:write("usage: gps-goto x y z\n")
  os.exit(2)
end

local gps = assert(devices.open("gps0"))
local robot = assert(devices.open("robotics0"))

local at = assert(gps.get())
assert(robot.setPosition(at.x, at.y, at.z, at.heading))

local done = assert(robot.wait(assert(robot.walkTo(x, y, z)))) -- how the walk went, once it's over
if not done.ok then
  print("stopped: " .. done.why)
  os.exit(1)
end
print("arrived")
