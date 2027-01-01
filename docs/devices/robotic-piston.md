---
title: Robotic Piston
section: Devices
order: 150
---

A robotic piston pushes, as a vanilla piston does, on any face a program names. It is how a computer
moves blocks.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `actuator` |
| Address | Cabled: it is known by its `id:` name |
| Faces | Every side but the one with its cable port |
| Queues | `actions` (how each move went; lossless) |
| Power | Nothing at rest; every push, extend or retract costs power (a server setting: see [Settings](/settings/#power-cost)) |
| Info | none beyond the common ones |

</div>

For the block, the plain and sticky kinds, and how to place it, see
[Robotic Piston](/hardware/robotic-piston/).

## How it moves

A push moves the blocks in front of it with vanilla piston mechanics, slide and all: the arm comes
out, and goes back by itself. A sticky piston pulls back what is in front of its arm
when the arm retracts. An arm cannot be pushed by other pistons. Breaking an arm breaks the piston, as with
vanilla's, so it leaves the bus.

A piston has a **front**: the side opposite its cable port. A program names a face by the world's
names or relative to that front, so `front` is the side away from the cable. See
[Faces](/concepts/faces/). It can take a Bluetooth card in its card slot instead of a cable.

Every move costs power, whether or not it moved anything. An arm already where it's asked to be
(extended, or pushed, when it's out; retracted when it's in) is no failure: nothing moves, it's
free, and its result is `ok`, as a lamp switched on that's already on.

## In mcos

Its file is `/dev/actuator0` (`actuator1` for the next; its type is `actuator`, as
[`lsdev`](/programs/lsdev/) names it).

- **Read:** its results, a line a move (`push ok`, `extend ok`, or `push failed blocked
  minecraft:obsidian east`: the block, `-` when none is named, and the face), as they come; a read
  with none waiting waits for one.
- **Write:** it takes no lines (`EINVAL`), but it can be opened only to write, for a program that moves it
  and doesn't read how it went: such a file holds nobody up
  ([Queues](/concepts/queues/#read-what-your-file-listens-to-or-hold-others-up)).
- **Poll:** ready for `IN` and `PRI` while a move's result is waiting to be read.
- **ioctls:** its methods below, by name, with the face as their argument, and `read`, the next move's
  result as a table (`nil`: none yet). None waits
  ([/dev](/mcos/dev/#a-devices-methods-are-its-ioctls)). A move that can't start is
  `nil`, its why, `EINVAL` (`EIO` for a `fault`, `EBUSY` while another runs) and the failure itself (`{why = "bad_argument", argument = 1, value =
  "sideways", expected = "face"}`); a
  piston that has left the bus (its cable cut, say) is `ENODEV`. `setLabel` sets its label, as on
  every device file.

A piston does [one action at a time](/concepts/interrupts/#one-action-at-a-time). With the
[devices library](/mcos/devices-library/), a move given while one runs waits, its thread only, until the arm
has moved:

```lua
local devices = require("devices")
local piston = assert(devices.open("actuator0"))
piston.extend("front")
piston.retract("front")              -- once it's out
local done = piston.read("actions")  -- how the first went, waiting for it
```

## With evtest

[`evtest`](/programs/evtest/) prints how each move went, any program's, until Ctrl+C. Here a push that worked, then one against
obsidian:

```
$ evtest actuator0
Device: actuator0, type actuator, id:e05a6c91-...
Queues: actions (lossless)
Testing ... (interrupt to exit)
2 actions event=push action=1 ok=true
4 actions event=push action=3 call.args.1=east call.progress=0 face=east name=minecraft:obsidian ok=false why=blocked
```

The fields are the ones in [Results](#results).

## Methods

A face is named as every device names one: `north`, `south`, `east`, `west`, `up`, `down`, or `front`, `back`, `left`,
`right`. A name that is no face fails with `{why = "bad_argument", argument = 1, value, expected =
"face"}`, its value the name given; so does a relative name when the piston has no front it knows,
or `left` and `right` when its front is up or down.

A move given with the `actions` [queue](/concepts/queues/) full is refused, `{why = "limit", of =
"actions", max}`, until some are read (mcos waits then).

### push(face) → action

Pushes on that face. The arm goes out and comes back on its own; its result, `push`, once it's back.
When something will not move, its result says so at once: `ok = false`, `why = "blocked"`, `name`
the first block down its line that won't move (obsidian, bedrock, a block entity), `""` when no
one block is to blame (more than a piston moves, the world's edge, a chunk not loaded), and `face`
the side. Its cable port's side has no arm: it's blocked there too, by what's on that side (its
cable, `modularcomputers:cable`, or `minecraft:air` when it's linked by Bluetooth). With its arm out
there already, nothing moves, and its result is `ok`.

### extend(face) → action

Pushes and leaves the arm out until `retract`; its result, `extend`, once it's out. With the
arm out already it stays out, free, its result at once: every extend has one, so a program waiting
for it never has to know which it was. Blocked, its result says so,
as `push`'s does, its cable port's side too.

### retract(face) → action

Takes the arm on that face back in; a sticky piston pulls what is in front of it. Its result,
`retract`, once it's in. With no arm out there, nothing moves, and its result is `ok` at once. On its
cable port's side it's blocked, as `push` is.

### sync() → boolean

Whether it's idle: `true` when no action of its own is under way, else `false`. It never waits; in
mcos, [`devices.sync`](/mcos/devices-library/) does, until it's idle. How its actions went is in its results.

## Results

How a move went: `{event = "push", action = 3, ok = true}` (or `extend`, `retract`), or blocked:
`{event = "push", ok = false, why = "blocked", name = "minecraft:obsidian", face = "east", call = {args = {"east"}, progress = 0}}`
(its `call`: the arguments as given, and nothing moved). Its
file reads them as lines, `push ok`, `push failed blocked minecraft:obsidian east`.

## Examples

A hidden door: a lever on a redstone card opens it (`retract`) and closes it (`extend`):

```lua
{% include piston-door.lua %}
```

A pusher, as a farm or a conveyor uses: a `push` every few seconds, waiting longer while it is
blocked:

```lua
{% include piston-pusher.lua %}
```

Every piston on the bus, pushed in turn, in bus order:

```lua
{% include piston-wave.lua %}
```
