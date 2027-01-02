---
title: Sound Card
section: Devices
order: 90
---

A sound card plays the samples a program writes to it, as a real card's DAC does. The players near
its block hear them.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `sound` (the kernel names it `dsp`, then `dsp1`) |
| Address | An expansion slot path such as `exp:0`, or a hub's |
| Formats | Rates 8000, 11025, 22050 or 44100 a second; unsigned 8-bit (`u8`), signed 16-bit little-endian (`s16le`) or IMA ADPCM (`ima_adpcm`); 1 or 2 channels |
| Buffer | One second of the current format |
| Interrupt | Raised while its `events` queue has something: its buffer has played down to half, or run out |
| Range | 32 blocks |
| Power | A draw while it has power (a server setting: see [Settings](/settings/#power-draw)) |
| Info | `kind` (`sound`) |

</div>

## How it plays

A write takes what fits in the buffer and says how much (nothing is dropped silently). A program
that is refused waits for the card's next event, which comes when the buffer has played down to half,
and tries again.
The card plays by game time: its block sends what is due, still encoded, to the players
near it, and their games decode and play it. It decodes IMA ADPCM itself.

Mono comes from the card's block. Stereo is two speakers half a block either side of the block, its left
channel on your left as you face its front, as a pair of speakers is (the block's own right, as
[faces](/concepts/faces/) are named), because the game does not place a stereo sound in the world.

Its [volume](#setvolumepercent--percent) is a percentage of the samples as written. At 0 it plays on, unheard.

The card powers on at full volume and OSS's defaults: 8000 a second, unsigned 8-bit, mono. Changing the format drops
what is queued. A new format that is the same as the old one drops nothing.

## In mcos

The card is OSS's `/dev/dsp` (`/dev/dsp1` for the next card), as on Linux.

```sh
cat /clip.raw > /dev/dsp
aplay /clip.wav
```

- **Write:** what you write plays. A write waits while the buffer is full, as a pipe's writer does,
  so a program never runs ahead of the sound. Each open to write starts at OSS's defaults (8000 a second,
  unsigned 8-bit, mono), so a raw file plays as written; what another program left queued in that
  same format plays on first.
- **Read:** the card plays; it does not record, so there are no bytes to read. Opened only to read, a file changes nothing: the
  card's format stays, and what's playing goes on. Its `next` gives the card's [events](#events).
- **Poll:** ready for `OUT` while the card has room; after a write that filled it, once it has played down to
  half. Opened to read, it is ready for `PRI` while an event waits.

With the [devices library](/mcos/devices-library/), beside the file the samples go to:

```lua
local devices = require("devices")
local card = assert(devices.open("dsp"))
local dsp = assert(io.open("/dev/dsp", "w"))
dsp:write(("\100\156"):rep(2000))  -- half a second of a buzz
dsp:flush()                        -- waits while the card's buffer is full
devices.sync(card)                 -- waits until it has all played
```

[`aplay`](/programs/aplay/) plays WAV files and sets the format for them. The file's ioctls are the card's methods below, by name,
and OSS's:

| ioctl | Argument | Does |
|---|---|---|
| `SNDCTL_DSP_SPEED` | a rate | sets the rate; answers what it is |
| `SNDCTL_DSP_SETFMT` | `AFMT_U8`, `AFMT_S16_LE` or `AFMT_IMA_ADPCM` | sets the encoding; answers its name |
| `SNDCTL_DSP_CHANNELS` | 1 or 2 | sets the channels; answers them |
| `SNDCTL_DSP_GETODELAY` | none | gives the bytes queued |
| `SNDCTL_DSP_RESET` | none | drops what is queued |
| `SNDCTL_DSP_SYNC` | none | waits until all that was queued has played |

A value the card does not play fails with `EINVAL` (an unknown format name too). An ADPCM block's
size, which OSS never had, is the card's own method:

<!-- lua-fragment -->
```lua
sys.ioctl(dsp, "setFormat", {block = 1024})
```

From the shell, [`/sys`](/mcos/dev/#sys-the-devices-as-text) has what it plays (`rate`, `encoding`, `channels`, `block`), `delay`, the bytes still
queued, and `volume`, set by writing it:

```sh
cat /sys/class/sound/dsp/rate
echo 50 > /sys/class/sound/dsp/volume
```

## With evtest

[`evtest`](/programs/evtest/) prints how full the card's buffer is at the two moments the card says it, down to half and run out,
until Ctrl+C. Started with `&`, then `cat clip.raw > /dev/dsp`, a sound longer than half the buffer:

```
$ evtest dsp &
Device: dsp, type sound, id:5c1be740-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=buffer capacity=8000 used=3800
2 events event=buffer capacity=8000 used=0
```

Watching changes nothing: the sound playing goes on, in its own format. The fields are the ones in [Events](#events).

## Methods

### setFormat({rate, encoding, channels, block}) → nothing

Sets what it plays. Any field left out stays. `encoding` is `"u8"`, `"s16le"` or `"ima_adpcm"`.
An unsupported value fails with `bad_argument`, its `expected` the field it's in and its `value`
the one given: `{why = "bad_argument", argument = 1, value = 9000, expected = "rate"}` (rates are
8000, 11025, 22050 and 44100), `encoding`, `channels` (1 or 2). `block` is for ADPCM only (WAV's block align: at most 8192, a
multiple of 4 times the channels, and larger than 4 bytes a channel, else
`bad_argument` with `expected = "block"`); switching to ADPCM without one gives 512 bytes a channel. What was
queued goes, unless the new format is the same as the old.

### getFormat() → {rate, encoding, channels, block}

The current format. `block` is 0 unless the encoding is ADPCM.

### setVolume(percent) → percent

Sets how loud it plays, from 0 (silent) to 100 (the samples as written), and gives what it's set to: a number past either
end is that end. It changes what's playing at once, and a new format or another program opening the file leaves it as it
is.

```lua
local devices = require("devices")
devices.open("dsp").setVolume(50)
```

### getVolume() → percent

How loud it plays.

### write(data) → count

Queues bytes to play and gives how many it took: fewer, or 0, when the buffer is full. Then wait for
the card's next [event](#events) and write the rest. (Writing to the file does this for you.)

### getDelay() → bytes

The bytes queued and not yet played (OSS's `SNDCTL_DSP_GETODELAY`).

### sync() → boolean

Has everything played?

- `true`: yes. Nothing is left to play.
- `false`: no, it is still playing. The card's next [event](#events) says when to ask again.

At the board it answers at once; in mcos it waits until everything has played.

### reset() → nothing

Drops what is queued, at once (OSS's `SNDCTL_DSP_RESET`). If something was, the card says its buffer
is empty.

## Events

Its `events` [queue](/concepts/queues/) says how full its buffer is, at the two moments a player cares
about: when it goes from above half to half or below, and when it runs out.

<!-- lua-fragment -->
```lua
{seq = 7, event = "buffer", used = 3800, capacity = 8000}   -- down to half: time to write more
{seq = 8, event = "buffer", used = 0, capacity = 8000}      -- it ran out
```

- `used` and `capacity` are bytes. A `capacity` is one second of the current format.
- The queue is lossy and one deep: a new event takes the place of one nobody read, as only the last says
  how the buffer is now.
- An event can be a little old by the time you read it, so take it as "try again now": call `write` or
  `sync` again, and wait for the next one if there is still no room, or it is still playing.
- A sound shorter than half the buffer gives only the last event. If both moments pass in one tick,
  there is one event, with nothing left.
- `reset` and a new format empty the buffer, so they give the event too, if anything was queued.
- At the end `used` can be a few bytes over 0: a last piece too short to play (half a stereo frame).

What is queued, the format, the volume and the event are saved with the world: a computer loaded again plays on.

Without mcos, the whole of playing a sound is this, `sound` the card's id:

```lua
local function play(sound, data)
  local function event()
    board.waitForInterrupt(nil, {sound, "events"})
    board.read(sound, "events")
  end
  while #data > 0 do
    local _, taken = board.invoke(sound, "write", data)
    data = data:sub(taken + 1)
    if #data > 0 then event() end                                 -- full: wait, and try again
  end
  while not select(2, board.invoke(sound, "sync")) do event() end -- until it has all played
end
```

## Examples

A tune, played through the file at OSS's defaults (the program only makes samples and writes them):

```lua
{% include sound-melody.lua %}
```

A doorbell: a redstone card hears the button, and the program sets a 16-bit format and waits for each ring
to end:

```lua
{% include sound-doorbell.lua %}
```

A stereo siren, written to the file while the card's own methods do the rest: `setFormat`, `devices.sync` to
finish, and `reset` to stop at once when `touch /tmp/siren.off` asks:

```lua
{% include sound-siren.lua %}
```

Unsigned 8-bit samples centre on 128 (silence), so a square wave is a run of bytes above it and a
run below. A 16-bit sample is `string.pack("<i2", value)`, from -32768 to 32767.
