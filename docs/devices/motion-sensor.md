---
title: Motion Sensor
section: Devices
order: 120
---

A motion sensor reports living things that move near the block it is installed in: which kind, and
where.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `motion` |
| Address | An expansion slot path such as `exp:0`, or a hub's |
| Range | 8 blocks around its block |
| Queues | `events` (lossy) |
| Power | A draw while it has power (a server setting: see [Settings](/settings/#power-draw)) |
| Info | `kind` (`motion_sensor`) |

</div>

A program sets nothing on it. It keeps looking at every living entity whose body reaches into a box
8 blocks around its block (players too; never the golem it's in); where one is, is its middle. It sees only what's in sight: a wall
or a closed door hides what's behind it, glass doesn't, and an invisible creature is never seen. An entity that has moved far enough in any
direction since the last look, or that it did not see last time (it came out from behind a wall, say), is an event. How often it looks, and how far is far
enough, are server settings (see [Settings](/settings/#device)). It works while a
running computer powers it.

## In mcos

With the [devices library](/mcos/devices-library/), its `event` waits for the next [event](#events):

```lua
local devices = require("devices")
local sensor = assert(devices.open("motion0"))  -- (motion1 for the next)
local seen = sensor.event()                    -- waits for one
print(seen.name, seen.at.forward, seen.at.right, seen.at.up)
local soon = sensor.event(5)                 -- or for 5 seconds at most: nil, when nothing came
```

Where is in blocks, from its computer's middle: 1.5 forward and -3 right is ahead and to its left. Each file
open on the sensor is given everything from its opening on: two programs each see it all.

From the shell, [`evtest motion0`](#with-evtest) prints them as they come. Its state is nothing but what it is, so it has only what
every device has in [`/sys`](/mcos/dev/#sys-the-devices-as-text); `/dev/motion0` has no bytes, and its
[ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) are `next` and the methods every device has.

## With evtest

[`evtest`](/programs/evtest/) prints each creature the sensor sees move, with where it is, until Ctrl+C:

```
$ evtest motion0
Device: motion0, type motion, id:4f0c2a9e-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=motion at.forward=1.5 at.right=-3.0 at.up=0.0 name=minecraft:pig
2 events event=motion at.forward=2.1 at.right=-3.0 at.up=0.0 name=minecraft:pig
```

The fields are the ones in [Events](#events).

## Methods

None of its own beyond [every device's](/devices/).

## Events

What it saw waits in its one [queue](/concepts/queues/), `events`: at the board,
`board.read(sensor, "events")`.

<!-- lua-fragment -->
```lua
local event = sensor.event()  -- {seq = 7, event = "motion", name = "minecraft:pig", at = {forward = 1.5, right = -3.0, up = 0.0}}
```

| Field | Value |
|---|---|
| `seq` | its number, growing |
| `event` | `"motion"` |
| `name` | the entity's type, such as `minecraft:pig` |
| `at` | `{forward, right, up}`: where it is from its computer's middle, in its frame, in blocks, to one decimal place (floats) |
| `lost` | present when events were dropped before this one was read: how many |

The queue is lossy: when it's full the oldest goes. Events are kept across a save, and dropped while no
program runs.

Where is in its computer's frame, as an [energy field card](/devices/energy-field-card/)'s
positions are: `forward` out of its front, `right` its own right (as every
[face](/concepts/faces/) is named), and `up`; in a [Bot Golem](/hardware/bot-golem/), its own
heading and its own right; for a card in an [expansion hub](/hardware/expansion-hub/), the hub's
middle and front, so a case and a golem facing the same way agree. So a program written for one computer works however it's turned.

## Examples

### Wait for something to come near

```lua
local sensor = assert(require("devices").open("motion0"))
print("something moved: " .. sensor.event().name)  -- waits until the sensor sees one
```

### An alarm that never stops watching

```lua
{% include motion-alarm.lua %}
```
[Download motion-alarm.lua](/examples/motion-alarm.lua)

The `while true do` loop is the program's whole event loop: it sleeps in `event` until something
moves. It needs a [redstone card](/devices/redstone-card/) as well, for the alarm's output. See
[Writing programs](/mcos/programs/).

### Count what walks past

```lua
{% include motion-census.lua %}
```
[Download motion-census.lua](/examples/motion-census.lua)

### A light that brightens as something comes near

```lua
{% include motion-nearlight.lua %}
```
[Download motion-nearlight.lua](/examples/motion-nearlight.lua)

Put the [redstone card](/devices/redstone-card/) in the same computer, and a lamp on top of it.
An event's coordinates are numbers, so the distance is plain arithmetic.
