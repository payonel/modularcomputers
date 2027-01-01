-- Walk the robot to a point relative to where it stands, and say how it went.
--
--   lua robotics-goto.lua forward [right [up]]
--
-- walk answers with its number once it has started; how it went is its result, in the device's actions
-- queue, which read waits for (it blocks, it does not yield). Exit status 0: it got there; 1: it
-- didn't, and why is printed ("blocked minecraft:stone front": the block in the way, and its face that
-- met it).
local devices = require("devices")

-- What a failed end says: its why, and a blocked one's block's name (- when none is named: its name is "") and the face
-- that met it.
local function reason(event)
  if event.why == "blocked" then
    return "blocked " .. (event.name ~= "" and event.name or "-") .. " " .. event.face
  end
  return event.why
end

local forward, right, up = tonumber(arg[1]), tonumber(arg[2] or "0"), tonumber(arg[3] or "0")
if not forward or not right or not up then
  io.stderr:write("usage: robotics-goto forward [right [up]]\n")
  os.exit(2)
end

local robot = assert(devices.open("robotics0"))
local action, why = robot.walk(forward, right, up) -- (its number, or nil and why it couldn't be given)
if not action then
  print(why)
  os.exit(1)
end
local done
repeat
  done = assert(robot.read("actions")) -- the next result, waiting for it
until done.action >= action
print(done.ok and "arrived" or reason(done))
os.exit(done.ok and 0 or 1)
