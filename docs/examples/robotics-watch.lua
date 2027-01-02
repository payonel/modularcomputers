-- Say what the robot does and what happens to it, whoever moves it: lua robotics-watch.lua &
--
-- Its event waits for the next thing that happens on the robot: how an action went, or a notice, what
-- no program asked for. Each has its event, and what else it says is in its
-- fields. Every file open on the robot is given everything, so this takes nothing from the program
-- that moves it.
local devices = require("devices")

local robot = assert(devices.open("robotics0"))
while true do
  local item = assert(robot.event())
  if item.event == "notice" then
    print("notice: " .. item.why)
    if item.why == "shove" then
      print("  by " .. item.drift.x .. " " .. item.drift.y .. " " .. item.drift.z .. ", turned " .. item.drift.heading)
    end
  elseif item.ok then
    print(item.event .. ": done")
  elseif item.why == "blocked" then
    print(item.event .. ": blocked by " .. item.name .. " at its " .. item.face)
  else
    print(item.event .. ": " .. item.why)
  end
end
