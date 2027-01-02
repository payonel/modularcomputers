---
title: GPS Card
section: Devices
order: 145
---

A GPS card tells programs where its computer is in the world, and the way it faces.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `gps` |
| Address | An expansion slot path such as `exp:0`, or a hub's |
| Queues | None |
| Power | Nothing to speak of |
| Info | `kind` (`gps`) |
| Recipe | A compass, a chip and a map (empty or drawn), over the board every card has |

</div>

Its numbers are the ones the game's debug screen (F3) shows: `x` grows to the east, `y` up and `z` to
the south, in whole blocks, and the heading is in degrees.

| Facing | `heading` |
|---|---|
| south | 0 |
| west | 90 |
| north | 180 |
| east | -90 |

It gives the place of the block it's in and the way that block's front faces: a case's, or an
[expansion hub](/hardware/expansion-hub/)'s when the card is in one. In a [Bot Golem](/hardware/bot-golem/) it's the
golem's own place and heading, as it is at that moment. It works everywhere, in every dimension.

A robot's [position](/devices/robotics/#where-it-is-its-position) is what the robot believes, and the card
never changes it: a program does, with `setPosition`.

## In mcos

With the [devices library](/mcos/devices-library/):

```lua
local devices = require("devices")
local gps = assert(devices.open("gps0"))  -- (gps1 for the next)
local at = gps.get()
print(at.x, at.y, at.z, at.heading)       -- 120  64  -300  180
```

From the shell, each number is a file in [`/sys`](/mcos/dev/#sys-the-devices-as-text):

```sh
cd /sys/class/gps/gps0
cat x y z heading
```

Its method is `/dev/gps0`'s [ioctl](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

It gives nothing by itself, so there's nothing to watch: it has no [queues](/concepts/queues/), and
[`evtest`](/programs/evtest/) says so and ends, with exit status 1:

```
$ evtest gps0
evtest: /dev/gps0: a device with no queues, which gives nothing to watch
```

## Methods

### get() → {x, y, z, heading}

Where it is now, and the way its computer faces. The heading is one of the four in the table above,
but for a robot caught in the middle of a turn, or turned by something else: then it's to a tenth of a
degree.

## Events

None.

## Examples

### Walk a robot to a place in the world

On a Bot Golem with a GPS card, `lua gps-goto.lua 120 64 -300` walks it there:

```lua
{% include gps-goto.lua %}
```
[Download gps-goto.lua](/examples/gps-goto.lua)
