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
| Queues | `events` (it moved or turned; lossy, only the last) |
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

`gps.event()` waits until it moves or turns, and answers where it is then:

```lua
while true do
  local now = gps.event()
  print(now.x, now.y, now.z, now.heading)
end
```

Its method is `/dev/gps0`'s [ioctl](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints where it is each time it moves or turns, until Ctrl+C:

```
$ evtest gps0
Device: gps0, type gps, id:7be21c40-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=change heading=-90 x=121 y=64 z=-300
```

The fields are the ones in [Events](#events).
Where it is when it starts isn't a change, so nothing is printed for it.

## Methods

### get() → {x, y, z, heading}

Where it is now, and the way its computer faces. The heading is one of the four in the table above,
but for a robot caught in the middle of a turn, or turned by something else: then it's to a tenth of a
degree.

## Events

In its `events` [queue](/concepts/queues/):

| Event | Fields | When |
|---|---|---|
| `change` | `x`, `y`, `z`, `heading` | its block in the world changed, or the way its computer faces |

<!-- lua-fragment -->
```lua
{seq = 12, event = "change", x = 121, y = 64, z = -300, heading = -90, lost = 3}
```

- The fields are `get`'s, as it is at that moment. A robot turning gives one at each step of the turn.
- The queue is lossy and one deep: a new event takes the place of one nobody read, as only the last says where
  it is now. `lost` counts the ones before it.
- A computer or a hub stays where it was built, so there it gives none.

## Examples

### Walk a robot to a place in the world

On a Bot Golem with a GPS card, `lua gps-goto.lua 120 64 -300` walks it there:

```lua
{% include gps-goto.lua %}
```
[Download gps-goto.lua](/examples/gps-goto.lua)
