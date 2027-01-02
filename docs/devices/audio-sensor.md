---
title: Audio Sensor
section: Devices
order: 130
---

An audio sensor hears what a player standing at its block would hear, and reports each sound: which
one, and where it came from.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `hearing` |
| Address | An expansion slot path such as `exp:0`, or a hub's |
| Range | The game's own range for each sound |
| Queues | `events` (lossy) |
| Power | A draw while it has power (a server setting: see [Settings](/settings/#power-draw)) |
| Info | `kind` (`audio_sensor`) |

</div>

It reports the sound the game plays, by its id, such as `minecraft:entity.pig.ambient`, and nothing
else about it (no category, no mob). It is exactly what the game plays: a skeleton's step is
`minecraft:entity.skeleton.step`, and the stone under it is silent. It hears every sound the server
sends to players, and the sounds players make of world events (a block broken plays its own break
sound). A sound counts if a player at the sensor's block would hear it. It works while a running
computer powers it.

## In mcos

With the [devices library](/mcos/devices-library/), its `event` waits for the next [event](#events):

```lua
local devices = require("devices")
local sensor = assert(devices.open("hearing0"))  -- (hearing1 for the next)
local heard = sensor.event()                    -- waits for one
print(heard.name, heard.at.forward, heard.at.right, heard.at.up)
local soon = sensor.event(5)                 -- or for 5 seconds at most: nil, when nothing came
```

Where is in blocks, from its computer's middle: 1.5 forward and -3 right is ahead and to its left. Each file
open on the sensor is given everything from its opening on: two programs each see it all.

From the shell, [`evtest hearing0`](#with-evtest) prints them as they come. Its state is nothing but what it is, so it has only what
every device has in [`/sys`](/mcos/dev/#sys-the-devices-as-text); `/dev/hearing0` has no bytes, and its
[ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) are `next`, `subscribe` and the methods every device has.

## With evtest

[`evtest`](/programs/evtest/) prints each sound the sensor hears, with where it came from, until Ctrl+C. It's the easy way to
learn a sound's name:

```
$ evtest hearing0
Device: hearing0, type hearing, id:81d2c07b-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=sound at.forward=1.5 at.right=-3.0 at.up=0.0 name=minecraft:entity.pig.ambient
```

The fields are the ones in [Events](#events).

## Methods

None of its own beyond [every device's](/devices/).

## Events

Each sound heard waits in its one [queue](/concepts/queues/), `events`: at the board,
`board.read(sensor, "events")`.

<!-- lua-fragment -->
```lua
local event = sensor.event()  -- {seq = 7, event = "sound", name = "minecraft:entity.pig.ambient", at = {forward = 1.5, right = -3.0, up = 0.0}}
```

| Field | Value |
|---|---|
| `seq` | its number, growing |
| `event` | `"sound"` |
| `name` | the sound's id |
| `at` | `{forward, right, up}`: where it came from, from its computer's middle, in its frame, in blocks, to one decimal place |
| `lost` | present when events were dropped before this one was read: how many |

The queue is lossy: when it's full the oldest goes. Events are kept
across a save, and dropped while no program runs. A [sound card](/devices/sound-card/) starting to
play is heard once at its start.

Where is in its computer's frame, as an [energy field card](/devices/energy-field-card/)'s
positions are: `forward` out of its front, `right` its own right (as every
[face](/concepts/faces/) is named), and `up`; in a [Bot Golem](/hardware/bot-golem/), its own
heading and its own right; for a card in an [expansion hub](/hardware/expansion-hub/), the hub's
middle and front, so a case and a golem facing the same way agree. So a program written for one computer works however it's turned.

## Examples

Run these with `lua name.lua &`, from a computer with an audio sensor. For why they loop without
yielding, see [Writing programs](/mcos/programs/).

### Count the first five sounds

```lua
local sensor = assert(require("devices").open("hearing0"))
for i = 1, 5 do
  print(i, sensor.event().name)  -- waits for each sound
end
```

### Log a base's doors and chests

```lua
{% include audio-log.lua %}
```
[Download audio-log.lua](/examples/audio-log.lua)

The patterns are Lua's: `%.` is a dot. `tail -f /home/sounds.log` follows the log.

### Point toward the last sound

```lua
{% include audio-pointer.lua %}
```
[Download audio-pointer.lua](/examples/audio-pointer.lua)

It needs a [redstone card](/devices/redstone-card/) in the same computer. The directions are the
computer's own (from its front), and so are the faces it lights, so it points at the noise however
the computer is turned.
