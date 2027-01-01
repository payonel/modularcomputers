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

`/dev/hearing0` (`hearing1` for the next) is a read-only file, an event a line:

```
minecraft:entity.pig.ambient 1.5 -3.0 0.0
```

That is `sound forward right up`: the sound's id, and where it came from, in blocks, from its
computer's middle (1.5 ahead and 3 to its left). A read with nothing waiting waits for the next event, and `poll` reports the
file readable (`IN`) while one waits. When events were dropped, a line `lost n` comes before the
next one. Opening it to write fails with `EACCES`.

```sh
tail -f /dev/hearing0
```

The [devices library](/mcos/devices-library/) gives the events as tables, with numbers for their coordinates:
`devices.open("hearing0").read()` waits for the next one, and `devices.event(sensor, 5)` waits at most that
long. The file's ioctls are the sensor's methods, by name, in any open mode, and `read`, which
[never waits](/mcos/dev/#a-devices-methods-are-its-ioctls) (`nil`: none yet; `sys.poll`'s `PRI` says when). A
sensor that is gone answers `ENODEV`. `setLabel` labels it, as for any device (see
[The sys library](/mcos/sys-api/)).

Each file open on the sensor gets everything from its opening on (a program and a `tail -f` each see it
all). Within one file, its lines and `read` take from the same events, in order: one read as a line
is gone from that file's `read`, and the other way round.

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
local event = sensor.read()  -- {seq = 7, event = "sound", name = "minecraft:entity.pig.ambient", at = {forward = 1.5, right = -3.0, up = 0.0}}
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
local f = io.open("/dev/hearing0")
for i = 1, 5 do
  print(i, f:read("l"))  -- waits for each sound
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
