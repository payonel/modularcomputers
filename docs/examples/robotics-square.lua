-- Walk the robot round a square, SIDE blocks a side, coming back where it started, facing as it
-- did. Each move is a method of the robotics device (an ioctl on its file) that answers at once with
-- its number, and its result comes later in the device's actions queue, saying whether it got there
-- (ok) or why not: the read ioctl waits for the next one. A result's action is the number of the move
-- it's for. If a walk is blocked, it stops there and says why (exit status 1).
local sys = require("sys")

local SIDE = tonumber(arg[1] or "4")

local robot = assert(sys.open("/dev/robotics0"))

-- What a failed end says: its why, and a blocked one's block's name (- when none is named: its name is "") and the face
-- that met it.
local function reason(event)
  if event.why == "blocked" then
    return "blocked " .. (event.name ~= "" and event.name or "-") .. " " .. event.face
  end
  return event.why
end

-- Gives the robot an action and waits for its result: ok, or false and why.
local function go(method, ...)
  local action, why = sys.ioctl(robot, method, ...) -- (its number, or nil and why it couldn't be given)
  if not action then
    return false, why
  end
  local done
  repeat
    done = assert(sys.ioctl(robot, "read", "actions")) -- the next result, waiting for it
  until done.action >= action
  return done.ok, reason(done)
end

for side = 1, 4 do
  local ok, why = go("walk", SIDE)
  if not ok then
    print("side " .. side .. ": " .. tostring(why))
    os.exit(1)
  end
  assert(go("turn", "right"))
end
print("back where it started")
