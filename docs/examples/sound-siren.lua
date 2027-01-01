-- An alarm siren: lua sound-siren.lua [seconds]
--
-- A tone sweeps up and down and swings between the card's two speakers, for SECONDS, or until
-- someone runs `touch /tmp/siren.off`. The sound is written to /dev/dsp, whose write waits while the
-- card's buffer is full; the card's own methods do the rest: setFormat (stereo), getFormat, getDelay
-- (what is still queued), reset (drop it, so the siren stops at once rather than playing on for its
-- last second) and sync (wait until it has all played).
local sys = require("sys")
local devices = require("devices")

local SECONDS = tonumber(arg[1]) or 10  -- how long it sounds, unless stopped
local RATE = 8000        -- frames a second (each frame a left and a right sample)
local CHUNK = 0.25       -- seconds of sound made at a time
local SWEEP = 1          -- seconds for the tone to rise and fall back, and the sound to cross over
local LOW, HIGH = 500, 1000  -- the sweep's pitches, in Hz
local SILENCE = 128      -- an unsigned 8-bit sample's middle
local VOLUME = 90        -- how far a wave swings from it
local STOP = "/tmp/siren.off"  -- the file that stops it

local dsp = assert(io.open("/dev/dsp", "w"))
local card = assert(devices.open("dsp"))
assert(card.setFormat({rate = RATE, encoding = "u8", channels = 2})) -- (an open of /dev/dsp to write sets its defaults: so after it)
local format = card.getFormat()
print(("siren: %d Hz, %s, %d channels"):format(format.rate, format.encoding, format.channels))

-- Frames 'from' to 'from + count - 1' of the siren, as bytes: left, right, left, right...
local phase = 0
local function frames(from, count)
  local out = {}
  for i = from, from + count - 1 do
    local t = (i / RATE) % SWEEP / SWEEP           -- where in the sweep, 0 to 1
    local rise = t < 0.5 and t * 2 or 2 - t * 2    -- up, then down
    phase = phase + (LOW + (HIGH - LOW) * rise) / RATE
    local wave = phase % 1 < 0.5 and VOLUME or -VOLUME
    out[#out + 1] = string.char(SILENCE + math.floor(wave * (1 - rise)), SILENCE + math.floor(wave * rise))
  end
  return table.concat(out)
end

local total, step = math.floor(SECONDS * RATE), math.floor(CHUNK * RATE)
local stopped = false
for from = 0, total - 1, step do
  dsp:write(frames(from, math.min(step, total - from)))
  dsp:flush()  -- waits while the card's buffer is full
  if sys.stat(STOP) then
    stopped = true
    break
  end
end

if stopped then
  local queued = card.getDelay()
  card.reset()  -- silence, now
  sys.unlink(STOP)
  print(("siren: stopped (%d bytes not played)"):format(queued))
else
  devices.sync(card)  -- waits until it has all played
  print("siren: done")
end
dsp:close()
