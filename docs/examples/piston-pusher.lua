-- Push whatever is in front of the piston every few seconds, as a farm's harvester or a block
-- conveyor does: lua piston-pusher.lua [face] &
--
-- push is a pulse: the arm goes out and comes back by itself. When nothing will move (the line
-- of blocks is too long, or something immovable is in the way) its result says so (blocked, the block
-- that won't move, or - when no one block is to blame, and the face: "blocked - east"):
-- the program says so once, waits longer, and tries again, so it costs little while blocked.
-- Every push costs power, moved or not.
local sys = require("sys")
local devices = require("devices")

local PERIOD = 2      -- seconds between pushes
local BLOCKED = 10    -- seconds to wait after a push that could not move anything
local LOG = "/home/pusher.log"

local face = arg[1] or "front"
local piston = assert(devices.open("actuator0"))

local function log(text)
  local file = assert(io.open(LOG, "a"))
  file:write(os.date("%c"), " ", text, "\n")
  file:close()
end

-- Waits for the result of the piston's action numbered 'action' (what its call answered): ok, or not,
-- why, and for blocked the block that won't move ("": no one block) and the face.
local function ended(piston, action)
  local got
  repeat
    got = assert(piston.next("actions"))
  until got.action >= action
  return got
end

-- What a failed end says: its why, and a blocked one's block's name (- for none: its name is "") and face.
local function said(got)
  if got.why == "blocked" then
    return "blocked " .. (got.name ~= "" and got.name or "-") .. " " .. got.face
  end
  return tostring(got.why)
end

local blocked = false
while true do
  local action, why = piston.push(face)
  local got = action and ended(piston, action)
  if got and got.ok then
    if blocked then
      log("moving again")
    end
    blocked = false
    sys.sleep(PERIOD)
  else
    if not blocked then
      log(got and said(got) or tostring(why))
    end
    blocked = true
    sys.sleep(BLOCKED)
  end
end
