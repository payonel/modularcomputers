-- Walk the robot to a point relative to where it stands, and say how it went.
--
--   lua robotics-goto.lua forward [right [up]]
--
-- A line written to the robotics device's file calls its method ("walk 3 -1"); how it went is the
-- walk's result, in the device's actions queue, which the read ioctl waits for (it blocks, it does
-- not yield). The file is open for both (r+): one open only to write has no queues to read. Exit
-- status 0: it got there; 1: it didn't, and why is printed ("blocked minecraft:stone front": the
-- block in the way, and its face that met it).
local sys = require("sys")

local DEVICE = "/dev/robotics0"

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

local robot = assert(sys.open(DEVICE, "r+"))
sys.write(robot, ("walk %s %s %s\n"):format(forward, right, up)) -- (a line takes effect as it's written)

local done
repeat
  done = assert(sys.ioctl(robot, "read", "actions")) -- the next result, waiting for it
until done.event == "walk" -- (a line's write gives no number: the first walk to end is taken as this one)
print(done.ok and "arrived" or reason(done))
os.exit(done.ok and 0 or 1)
