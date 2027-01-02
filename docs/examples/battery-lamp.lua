-- Lights the redstone card's front face while the battery is low.
-- Usage: lua lamp.lua [percent] &
local sys = require("sys")
local devices = require("devices")

local BATTERY = "/sys/class/power_supply/BAT0"
local LOW = tonumber((...)) or 20
local card = assert(devices.open("redstone0"))

local function percent()
  local file = assert(io.open(BATTERY .. "/capacity"))
  local text = file:read("l")
  file:close()
  return tonumber(text)
end

local watch = assert(sys.inotify())
sys.watch(watch, BATTERY)
while true do
  card.wait(card.set({front = {powered = percent() <= LOW and 15 or 0}}))
  sys.read(watch) -- waits for the next whole percent
end
