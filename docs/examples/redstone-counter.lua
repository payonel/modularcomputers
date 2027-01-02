-- Count the pulses that come in on the right face (a button, a hopper clock, a daylight sensor) and
-- log how many came each minute, a line a minute: "Day 3 08:12:00 4".
--
-- It asks the card's get for a face's level now, and its event, given no time to wait, for each
-- change the card kept since the last look. The card keeps its changes (as many as its queue holds) while the
-- program sleeps, so sys.sleep is the whole wait and no pulse between looks is missed. Changes it
-- had to drop are counted in the next one's "lost".
local sys = require("sys")
local devices = require("devices")

local FACE = "right"            -- where the pulses come in
local PERIOD = 60              -- seconds between counts
local LOG = "/home/pulses.log" -- a line a count, appended

local card = assert(devices.open("redstone0"))

local was = card.get({FACE})[FACE].level

while true do
  sys.sleep(PERIOD)
  local pulses, lost = 0, 0
  local event = card.event(0)
  while event do -- (everything since the last look, oldest first: the changes, and how any program's sets went)
    lost = lost + (event.lost or 0)
    if event.event == "change" and event.face == FACE then
      if event.level > 0 and was == 0 then
        pulses = pulses + 1 -- off to on: a pulse
      end
      was = event.level
    end
    event = card.event(0)
  end
  local log = assert(io.open(LOG, "a"))
  log:write(os.date("%c"), " ", pulses, lost > 0 and " (some changes lost)" or "", "\n")
  log:close() -- (a disk's file shows what's written when it's closed)
end
