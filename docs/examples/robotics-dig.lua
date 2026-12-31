-- Dig a tunnel: break the block in front with what the robot holds (a pickaxe), walk into the
-- space, and again, LENGTH times. It breaks as a player does with that tool: swing answers at once
-- with its number, and its result comes in the device's actions queue once it's done, or couldn't
-- be. It stops at what it can't break or walk into, and says how far it got.
local sys = require("sys")

local LENGTH = tonumber(arg[1] or "8")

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

local held = sys.ioctl(robot, "held")
print("digging with " .. (held and held.name or "a bare hand"))

for dug = 0, LENGTH - 1 do
  local ahead = assert(sys.ioctl(robot, "scan", "front"))[1] -- (the first thing there: a creature, else its block)
  if ahead.kind == "block" then
    local swung, why = go("swing", "front")
    if not swung then
      print("stopped after " .. dug .. ": " .. tostring(why))
      os.exit(1)
    end
  end
  local walked, why = go("walk", 1)
  if not walked then
    print("stopped after " .. dug .. ": " .. tostring(why))
    os.exit(1)
  end
end
print("dug " .. LENGTH)
