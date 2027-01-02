-- Point at the last sound: twice a second, the redstone card lights the one face that looks most
-- toward the last sound the audio sensor heard (front, back, left, right, up or down: the
-- computer's own), and darkens the others. Put lamps on the block's faces and they show where the
-- noise is, however the computer is turned.
--
-- Each sound the sensor heard says where it was in its at: how far forward, right and up of the
-- computer. devices.event, given no time to wait, takes the ones heard since the last look.
local sys = require("sys")
local devices = require("devices")

local LOOK = 0.5 -- seconds between looks

local sensor = assert(devices.open("hearing0"))
local card = assert(devices.open("redstone0"))
card.subscribe("events") -- (not how its sets went: this program doesn't take that)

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
  repeat -- (the newest one heard since the last look)
    local sound = devices.event(sensor, 0)
    last = sound or last
  until not sound
  if last then
    local face = toward(last.at.forward, last.at.right, last.at.up)
    if face ~= lit then
      local faces = {}
      for _, name in ipairs({"front", "back", "left", "right", "up", "down"}) do
        faces[name] = {powered = name == face and 15 or 0}
      end
      card.set(faces)
      lit = face
    end
  end
  sys.sleep(LOOK)
end
