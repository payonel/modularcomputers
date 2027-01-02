---
title: Redstone Card
nav: Redstone Card
section: Devices
order: 50
---

A redstone card puts out a redstone signal on any face of the block it is installed in, and reads
the signal on each face.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `redstone` |
| Address | An expansion slot path such as `exp:0`, or a hub's |
| Queues | `actions` (how each `set` went; lossless), `events` (faces the world changed; lossy) |
| Power | Nothing at rest; each change of an output costs power (a server setting: see [Settings](/settings/#power-cost)) |
| Info | `kind` (`redstone`) |

</div>

It works where it is installed: in a [case](/hardware/case/) it sets and reads
redstone at the case, in an [expansion hub](/hardware/expansion-hub/) at the hub. A block may hold
several cards. On each face it puts out the strongest signal of any of its cards. Without power it
puts out nothing.

## Faces

All six, by [face](/concepts/faces/) name: `north`, `south`, `east`, `west`, `up`, `down`, or
`front`, `back`, `left`, `right` relative to the block's front. Answers always use the world's
names. Each face has two numbers:

- `level`: the signal there, 0 to 15, coming in or put out by any card in the block.
- `powered`: the signal this card puts out there, 0 to 15.

So a second card beside one that puts out 15 reads `level = 15, powered = 0`.

## In mcos

With the [devices library](/mcos/devices-library/) the card is a table of its methods, and its `event` waits for
the next thing that happens on it: a face changed (`event = "change"`), or a set was done (`event = "set"`).

```lua
local devices = require("devices")
local card = assert(devices.open("redstone0"))  -- (redstone1 for the next card)
card.wait(card.set({north = {powered = 15}}))   -- sets it, and waits until it's done
print(card.get().west.level)
local item = card.event()                       -- waits until something happens on it
if item.event == "change" then
  print(item.face, item.level)
end
```

A program that sets the card again and again waits for each set, as this one does, or takes what happens with `event`.
[Queues](/concepts/queues/#take-what-your-file-is-given-or-hold-others-up) explains why.

The card does [one action at a time](/concepts/interrupts/#one-action-at-a-time): a change in the world
isn't at once, so a `set` has its result once it's applied. A `set` or a `get` given meanwhile waits for that, its thread only:
a `get` after a `set` always sees it.

From the shell, each face is a directory in [`/sys`](/mcos/dev/#sys-the-devices-as-text), with its `level` and its `powered`, which is
set by writing it:

```sh
cat /sys/class/redstone/redstone0/west/level
echo 15 > /sys/class/redstone/redstone0/north/powered
```

Under both are the card's [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls), its methods by name on `/dev/redstone0`, which has
no bytes to read or write.

## With evtest

[`evtest`](/programs/evtest/) prints each change of a face's signal that comes from the world, and the result of each `set`, any
program's, until Ctrl+C. Started with `&`, a lever on the north side is pulled, then
`echo 15 > /sys/class/redstone/redstone0/up/powered`:

```
$ evtest redstone0 &
Device: redstone0, type redstone, id:7be1d4a2-...
Queues: actions (lossless), events (lossy)
Testing ... (interrupt to exit)
1 events event=change face=north level=15 powered=0
3 actions event=set action=2 ok=true result.down.level=0 result.down.powered=0 result.east.level=0 result.east.powered=0 result.north.level=15 result.north.powered=0 result.south.level=0 result.south.powered=0 result.up.level=15 result.up.powered=15 result.west.level=0 result.west.powered=0
```

The fields are the ones in [Changes and results](#changes-and-results).
The faces as they are when it starts aren't printed: their files in `/sys` say them.

## Methods

### get([sides]) → table

Every face as `{level, powered}`, by world name: `{north = {level = 7, powered = 7}, ...}`. With a
table, only the faces it names, as keys or as a list of names, relative names too (`{"front"}`
answers the face that is the block's front, by its world name). An unknown face fails with
`{why = "bad_argument", argument = 1, value = "northwest", expected = "face"}` (its value the name
given).

<!-- lua-fragment -->
```lua
local west = card.get({"west"}).west.level
```

### set(sides) → action

Takes a table in the same shape and sets each face it names:
`{north = {powered = 11}}`.
`powered` is the signal to put out; it is clamped to 0 through 15 and must be an integer
(else `{why = "bad_argument", argument = 1, value = 1.5, expected = "integer"}`). `level` is what is detected, so it is ignored, and a face the
table leaves out stays as it was. Answers its number at once; once applied, its result, `set`, carries
every face as `get()` gives them (`result`). The arguments are all checked
before anything changes, so a table with one bad face changes nothing. An unknown face fails with
`bad_argument`, `expected = "face"`; a face that is not a table, with `bad_argument`,
`expected = "table"` (its value the type given, `"number"`). Each output that changes costs
power.

Given with the `actions` queue full, a `set` is refused, `{why = "limit", of = "actions", max}`, until
some are read.

<!-- lua-fragment -->
```lua
card.set({north = {powered = 15}, up = {powered = 0}})
```

### sync() → boolean

Whether it's idle: `true` when no action of its own is under way, else `false`. At the board
it answers at once; in mcos it waits until it's idle, as [`devices.sync`](/mcos/devices-library/) does. How its
actions went is in its results.

## Changes and results

A change to a face's state from the world, a signal coming in or another card in the block, comes in
the `events` queue. This card's own changes don't: its `set`'s result says them. A change is the face as
it is now:

| Field | Value |
|---|---|
| `event` | `"change"` |
| `face` | the face, by world name |
| `level` | the signal there, 0 to 15 |
| `powered` | this card's output there |

A `set`'s result, in the `actions` queue, is
`{event = "set", action = 12, ok = true, result = {north = {level = 15, powered = 15}, ...}}`.

`events` is lossy: when it's full the oldest change goes, and the next one read says how many did,
`lost`. A result never is dropped. Both are kept across a save, and dropped when no program runs on the
computer.

## Examples

Run these with `lua name.lua`, from a computer with a redstone card and something on its
faces (add `&` to keep the shell). Each is a complete program. For why they loop without yielding,
see [Writing programs](/mcos/programs/).

### Set an output

```lua
local card = assert(require("devices").open("redstone0"))
card.set({north = {powered = 15}})  -- 0 to 15
```

From a shell, `echo 15 > /sys/class/redstone/redstone0/north/powered` does the same.

### Read an input

```lua
local card = assert(require("devices").open("redstone0"))
local west = card.get({"west"}).west
print("west is " .. west.level .. ", " .. west.powered .. " of it this card's")
```

### Blink a lamp forever

```lua
{% include redstone-blink.lua %}
```
[Download redstone-blink.lua](/examples/redstone-blink.lua)

### Follow an input

```lua
{% include redstone-mirror.lua %}
```
[Download redstone-mirror.lua](/examples/redstone-mirror.lua)

`card.event()` waits until something happens on the card, so the program uses no time while the
signal is steady. The [redstone tutorial](/tutorials/redstone/) walks through both programs.

### A door that closes by itself

```lua
{% include redstone-door.lua %}
```
[Download redstone-door.lua](/examples/redstone-door.lua)

The door's own sets don't wake it: it's given only what the world changes.

### Count pulses

```lua
{% include redstone-counter.lua %}
```
[Download redstone-counter.lua](/examples/redstone-counter.lua)

The card keeps as many changes as its `events` queue holds: a pulse is two, so with more pulses a period
than half its capacity some are lost (the log says so). Shorten `PERIOD` for a faster clock.
