-- Keep a census of what walks past: a count of each kind of mob the motion sensor reports, kept in
-- a file, a line a kind ("minecraft:pig 12"), sorted by name. `cat /home/census.txt` shows it.
--
-- The sensor's event waits until it sees something, so the loop never spins. A mob that keeps moving is
-- counted each time it is seen moving: this counts sightings, not mobs.
local devices = require("devices")

local CENSUS = "/home/census.txt"

local counts = {}
local sensor = assert(devices.open("motion0"))

local function save()
  local kinds = {}
  for kind in pairs(counts) do
    kinds[#kinds + 1] = kind
  end
  table.sort(kinds)
  local out = assert(io.open(CENSUS, "w"))
  for _, kind in ipairs(kinds) do
    out:write(kind, " ", counts[kind], "\n")
  end
  out:close()
end

while true do
  local seen = assert(sensor.event())
  counts[seen.name] = (counts[seen.name] or 0) + 1
  save()
end
