-- Count the pulses that come in on the west face (a button, a hopper clock, a daylight sensor) and
-- log how many came each minute, a line a minute: "Day 3 08:12:00 4".
--
-- It asks the card's get for a face's level now, and devices.event, given no time to wait, for each
-- change the card kept since the last look. The card keeps its changes (as many as its queue holds) while the
-- program sleeps, so sys.sleep is the whole wait and no pulse between looks is missed. Changes it
-- had to drop are counted in the next one's "lost". It subscribes to the events queue alone: were it to
-- take actions too (every program's sets) and sleep, the others' sets would wait for it.
local sys = require("sys")
local devices = require("devices")

local FACE = "west"            -- where the pulses come in
local PERIOD = 60              -- seconds between counts
local LOG = "/home/pulses.log" -- a line a count, appended

local card = assert(devices.open("redstone0"))
card.subscribe("events")

local was = card.get({FACE})[FACE].level

while true do
  sys.sleep(PERIOD)
  local pulses, lost = 0, 0
  local event = devices.event(card, 0)
  while event do -- (every change since the last look, oldest first)
    lost = lost + (event.lost or 0)
    if event.face == FACE then
      if event.level > 0 and was == 0 then
        pulses = pulses + 1 -- off to on: a pulse
      end
      was = event.level
    end
    event = devices.event(card, 0)
  end
  local log = assert(io.open(LOG, "a"))
  log:write(os.date("%c"), " ", pulses, lost > 0 and " (some changes lost)" or "", "\n")
  log:close() -- (a disk's file shows what's written when it's closed)
end
