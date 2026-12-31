-- Point at the last sound: twice a second, the redstone card lights the one face that looks most
-- toward the last sound the audio sensor heard (front, back, left, right, up or down: the
-- computer's own), and darkens the others. Put lamps on the block's faces and they show where the
-- noise is, however the computer is turned.
--
-- It reads the sensor's events queue through its file's read ioctl (each sound a table, its at: how
-- far forward, right and up it was from the computer, its front's way) while sys.poll says there is
-- one, and calls the redstone card's set, every face in one call (faces named from its front, as the
-- sensor's numbers are), on a file open only to write: nothing reads its results.
local sys = require("sys")

local LOOK = 0.5 -- seconds between looks

local sensor = assert(sys.open("/dev/hearing0"))
local waiting = {[sensor] = {PRI = true}}
local card = assert(sys.open("/dev/redstone0", "w"))

-- The face toward a direction: the axis it is most along.
local function toward(forward, right, up)
  local af, ar, au = math.abs(forward), math.abs(right), math.abs(up)
  if af >= ar and af >= au then
    return forward >= 0 and "front" or "back"
  elseif au >= ar then
    return up >= 0 and "up" or "down"
  end
  return right >= 0 and "right" or "left"
end

local lit
while true do
  local last
  while next(sys.poll(waiting, 0)) do -- (the newest one heard since the last look)
    last = assert(sys.ioctl(sensor, "read", "events"))
  end
  if last then
    local face = toward(last.at.forward, last.at.right, last.at.up)
    if face ~= lit then
      local faces = {}
      for _, name in ipairs({"front", "back", "left", "right", "up", "down"}) do
        faces[name] = {powered = name == face and 15 or 0}
      end
      sys.ioctl(card, "set", faces)
      lit = face
    end
  end
  sys.sleep(LOOK)
end
