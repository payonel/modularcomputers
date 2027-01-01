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

`/dev/redstone0` (`redstone1` for the next card) is text, a line a face, in this order:

```
north 7 7
south 0 0
east 0 0
west 9 0
up 0 0
down 0 0
```

Each line is `face level powered`. The state is taken at the first read after the file is opened
or sought back to its start, so a read from the start always gives the faces as they are then.

A line written is a call of the card's `set` method, by its own name, as an ioctl is: `set`, then a
face and its signal, as many pairs as you like, all in one call, taking effect once the line is
written (flushed), as a sysfs attribute does: `set north 11` is `set({north = {powered = 11}})`,
and `set north 11 south 0` sets both. Relative names work too (`set front 15`). A line that is
not `set`'s call (`north 11`, without its method; a face without its number) fails the write with
`EINVAL`, and so does an unknown face (`bad_argument`, `expected = "face"`).

The file is always readable (`poll`'s `IN`) and writable (`OUT`). A change to any face since the
file was last sought to its start shows as `PRI`, and stays until the file is sought there again
(`f:seek("set", 0)`, `sys.lseek(fd, 0, "set")`), as a GPIO's value file does. `tail -f` shows the
faces again each time they change.

```sh
cat /dev/redstone0
echo "set north 15" > /dev/redstone0
tail -f /dev/redstone0
```

From a program, the [devices library](/mcos/devices-library/) has the card's methods, and its `read` waits for
what comes in the card's [queues](/concepts/queues/): the next change of `"events"`, the next set's result
of `"actions"`.

```lua
local devices = require("devices")
local card = assert(devices.open("redstone0"))
card.listen("events")       -- only what the world changes: this program reads no set's result
card.set({north = {powered = 15}})
local change = card.read()  -- waits until a face changes
print(change.face, change.level)
```

A program that only sets writes lines to the file, open only to write, or listens to `events` as this one
does, and need read nothing. [Queues](/concepts/queues/#read-what-your-file-listens-to-or-hold-others-up)
explains why.

The file's ioctls are the same methods, by name, in any open mode, and `read` and `listen`; they
[never wait](/mcos/dev/#a-devices-methods-are-its-ioctls). A method that fails answers `nil`, its why,
`EINVAL` (`EIO` for a `fault`, `EBUSY` while a `set` is being applied) and the failure itself (`{why = "bad_argument", ...}`: see [/dev](/mcos/dev/)); a card that
is gone, `ENODEV`. `setLabel` labels the card, as for any device (see
[The sys library](/mcos/sys-api/)).

`sys.poll`'s `PRI` is on while the file has a change or a result unread; seeking to its start turns off the
changes' (the state read there has them in it), never a result's. So a program that polls the file and
doesn't read results listens only to the changes.

The card does [one action at a time](/concepts/interrupts/#one-action-at-a-time): a change in the world
isn't at once, so a `set` has its result once it's applied. A
`set` or a `get` given while a `set` waits is refused until it's applied, and the devices library waits for
that, its thread only: a `get` after a `set` always sees it. A line written to the file waits the same way.

## With evtest

[`evtest`](/programs/evtest/) prints each change of a face's signal that comes from the world, and the result of each `set`, any
program's, until Ctrl+C. Started with `&`, a lever on the north side is pulled, then `echo "set up 15" > /dev/redstone0`:

```
$ evtest redstone0 &
Device: redstone0, type redstone, id:7be1d4a2-...
Queues: actions (lossless), events (lossy)
Testing ... (interrupt to exit)
1 events event=change face=north level=15 powered=0
3 actions event=set action=2 ok=true result.down.level=0 result.down.powered=0 result.east.level=0 result.east.powered=0 result.north.level=15 result.north.powered=0 result.south.level=0 result.south.powered=0 result.up.level=15 result.up.powered=15 result.west.level=0 result.west.powered=0
```

The fields are the ones in [Changes and results](#changes-and-results).
The faces as they are when it starts aren't printed: `cat /dev/redstone0` says them.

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

Whether it's idle: `true` when no action of its own is under way, else `false`. It never waits; in
mcos, [`devices.sync`](/mcos/devices-library/) does, until it's idle. How its actions went is in its results.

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

A program drives the card by writing lines to its file and reading it back, or through its methods. Run these with `lua name.lua`, from a computer with a redstone card and something on its
faces (add `&` to keep the shell). Each is a complete program. For why they loop without yielding,
see [Writing programs](/mcos/programs/).

### Set an output

```lua
local f = io.open("/dev/redstone0", "w")
f:write("set north 15\n")  -- set's call: "set face strength", 0 to 15
f:close()
```

A line written takes effect when it is flushed (`f:flush()`, or closing the file). From a shell,
`echo "set north 15" > /dev/redstone0` does the same.

### Read an input

```lua
local f = io.open("/dev/redstone0")
local text = f:read("a")  -- one line a face: "west 9 0"
local level = tonumber(text:match("west (%d+)"))
print("west is " .. level)
```

Each line is `face level powered`: the signal on that face, and how much of it is this card's own.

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

`card.read()` waits until the card reports a change, so the program uses no time while the
signal is steady. The [redstone tutorial](/tutorials/redstone/) walks through both programs.

### A door that closes by itself

```lua
{% include redstone-door.lua %}
```
[Download redstone-door.lua](/examples/redstone-door.lua)

The door's own sets don't wake it: it listens only to what the world changes.

### Count pulses

```lua
{% include redstone-counter.lua %}
```
[Download redstone-counter.lua](/examples/redstone-counter.lua)

The card keeps as many changes as its `events` queue holds: a pulse is two, so with more pulses a period
than half its capacity some are lost (the log says so). Shorten `PERIOD` for a faster clock.
