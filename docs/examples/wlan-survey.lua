-- A site survey: listen to the air for a while, and write down every card heard and how far away
-- it is, nearest first.
--
-- The network card's events are its traffic, one for each frame sent or taken: a frame that came has
-- arrived, its address the other card's and its distance in blocks, the card's own measure, which no
-- socket gives. devices.event waits for the next, or for the time left, so the program uses nothing
-- while the air is quiet.
--
-- usage: lua wlan-survey.lua [report [seconds]]
local devices = require("devices")
local sys = require("sys")

local REPORT = arg[1] or "/home/survey.txt"
local SECONDS = tonumber(arg[2]) or 10 -- how long it listens

local card = assert(devices.open("network0"))
local nearest = {} -- each card heard, to its nearest distance
local stop = sys.uptime() + SECONDS

while sys.uptime() < stop do
  local frame = devices.event(card, stop - sys.uptime())
  if frame and frame.event == "arrived" then
    nearest[frame.address] = math.min(nearest[frame.address] or math.huge, frame.distance)
  end
end

local cards = {}
for address in pairs(nearest) do
  cards[#cards + 1] = address
end
table.sort(cards, function(a, b)
  return nearest[a] < nearest[b]
end)
local out = assert(io.open(REPORT, "w"))
for _, address in ipairs(cards) do
  out:write(string.format("%s %.1f\n", address, nearest[address]))
end
out:close()
print(#cards .. " cards heard; see " .. REPORT)
