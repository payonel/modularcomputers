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
| Power | Nothing at rest; every push, extend or retract costs power, more the more blocks it moves (a server setting: see [Settings](/settings/#power-cost)) |
| Info | none beyond the common ones |

</div>

For the block, the plain and sticky kinds, and how to place it, see
[Robotic Piston](/hardware/robotic-piston/). A robot has the same methods with a [piston card](/devices/piston-card/).

## How it moves

A push moves the blocks in front of it with vanilla piston mechanics, slide and all: the arm comes
out, and goes back by itself. A sticky piston pulls back what is in front of its arm
when the arm retracts. An arm cannot be pushed by other pistons. Breaking an arm breaks the piston, as with
vanilla's, so it leaves the bus.

A piston has a **front**, the side with a status panel, facing the player who placed it. A program names its faces from
there: `front`, `back`, `left`, `right`, `up` and `down`, whichever side its cable port is on. See
[Faces](/concepts/faces/). It can take a Bluetooth card in its card slot instead of a cable.

Every move costs power, for each block it moves: a push of three blocks costs three times a push of one, and a retract
of a sticky piston pays for what it pulls. An arm moving alone costs what one block does. A push that fails pays in
full, for the blocks it pushed on. A sticky piston's push pays
for what its arm brings back too, as for a push of it. An arm already where it's asked to be
(extended, or pushed, when it's out; retracted when it's in) is no failure: nothing moves, it's
free, and its result is `ok`, as a lamp switched on that's already on.

## In mcos

It's `actuator0` (`actuator1` for the next; its type is `actuator`, as [`lsdev`](/programs/lsdev/) names it). With the
[devices library](/mcos/devices-library/):

```lua
local devices = require("devices")
local piston = assert(devices.open("actuator0"))
local sid = piston.extend("front")
local done = piston.wait(sid)        -- how it went, once it's out
print(done.event, done.ok, done.why or "")
```

A piston does [one action at a time](/concepts/interrupts/#one-action-at-a-time): a move given while one runs waits until the
arm has moved, its thread only. A program that moves it and never wants to know how it went
opens its file [only to write](/concepts/queues/#take-what-your-file-is-given-or-hold-others-up).

From the shell, a method's file in [`/sys`](/mcos/dev/#calling-a-method-from-the-shell) takes the face:

```sh
echo front > /sys/class/actuator/actuator0/methods/push
```

Its methods are `/dev/actuator0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints how each move went, any program's, until Ctrl+C. Here a push that worked, then one against
obsidian:

```
$ evtest actuator0
Device: actuator0, type actuator, id:e05a6c91-...
Queues: actions (lossless)
Testing ... (interrupt to exit)
2 actions event=push action=1 ok=true
4 actions event=push action=3 call.args.1=left call.progress=0 face=left name=minecraft:obsidian ok=false why=blocked
```

The fields are the ones in [Results](#results).

## Methods

A face is named as every device names one: `front`, `back`, `left`, `right`, `up` or `down`. A name that is no face
fails with `{why = "bad_argument", argument = 1, value, expected = "face"}`, its value the name given.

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

Whether it's idle: `true` when no action of its own is under way, else `false`. At the board
it answers at once; in mcos it waits until it's idle, as [`devices.sync`](/mcos/devices-library/) does. How its
actions went is in its results.

## Results

How a move went: `{event = "push", action = 3, ok = true}` (or `extend`, `retract`), or blocked:
`{event = "push", ok = false, why = "blocked", name = "minecraft:obsidian", face = "left", call = {args = {"left"}, progress = 0}}`
(its `call`: the arguments as given, and nothing moved).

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
