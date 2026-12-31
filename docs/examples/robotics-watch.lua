-- Say what the robot does and what happens to it, whoever moves it: lua robotics-watch.lua &
--
-- The read ioctl waits for the robot's next item, from any of its queues: how an action went (actions),
-- or a notice, what no program asked for (events). Each has its event, and what else it says is in its
-- fields. Every file open on the robot is given everything, so this takes nothing from the program
-- that moves it.
local sys = require("sys")

local robot = assert(sys.open("/dev/robotics0"))
while true do
  local item = assert(sys.ioctl(robot, "read"))
  if item.event == "notice" then
    print("notice: " .. item.why)
    if item.why == "shove" then
      print("  forward " .. item.drift.forward .. ", right " .. item.drift.right .. ", turned " .. item.drift.heading)
    end
  elseif item.ok then
    print(item.event .. ": done")
  elseif item.why == "blocked" then
    print(item.event .. ": blocked by " .. item.name .. " at its " .. item.face)
  else
    print(item.event .. ": " .. item.why)
  end
end
