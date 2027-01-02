-- A doorbell: when a button wired to the computer is pressed, play a two-tone chime ("ding-dong").
--
-- The button's signal comes in on a redstone card, whose event waits for the next thing that happens on
-- it: no busy wait. The chime is 16-bit, so the program sets the sound card's format, and makes the chime once.
-- It's written to /dev/dsp, whose write waits while the card's buffer is full, and devices.sync waits
-- until it has played out, so a second press while it rings does not pile up rings.
local devices = require("devices")

local BUTTON = "front"   -- the face the button's signal comes in on
local RATE = 11025       -- samples a second
local DING, DONG = 660, 520  -- the two tones' pitches, in Hz
local TONE = 0.4         -- seconds each tone lasts
local VOLUME = 12000     -- the loudest sample (16-bit samples go to 32767)

-- A tone fading out, as a struck chime does: a sine wave whose loudness falls away.
local function tone(hz)
  local count = math.floor(TONE * RATE)
  local out = {}
  for i = 0, count - 1 do
    local fade = 1 - i / count
    out[#out + 1] = string.pack("<i2", math.floor(VOLUME * fade * fade * math.sin(2 * math.pi * hz * i / RATE)))
  end
  return table.concat(out)
end

local chime = tone(DING) .. tone(DONG)

local dsp = assert(io.open("/dev/dsp", "w"))
local card = assert(devices.open("dsp"))
assert(card.setFormat({rate = RATE, encoding = "s16le", channels = 1})) -- (an open of /dev/dsp to write sets its defaults: so after it)

local redstone = assert(devices.open("redstone0"))

local was = redstone.get({BUTTON})[BUTTON].level > 0 -- (whether the button is pressed)
while true do
  local change = assert(redstone.event()) -- waits until something happens on the card
  if change.event == "change" and change.face == BUTTON then
    local now = change.level > 0
    if now and not was then
      dsp:write(chime)
      dsp:flush()         -- waits while the card's buffer is full
      devices.sync(card)  -- and until it has all played
    end
    was = now
  end
end
