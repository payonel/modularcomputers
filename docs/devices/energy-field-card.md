---
title: Energy field card
section: Devices
order: 158
---

An energy field card suspends a creature or an item in a sphere of translucent blue energy. What it
holds hangs in place and can't act: it doesn't move, attack or react (a creeper doesn't blow, a
player can't hit or use anything). The field moves, and what it holds with it: lift a friend to a
higher floor, or hold a mob out of the way. It never moves blocks. It hums up as it takes hold,
hums softly round what it holds, and powers down as it lets go. A [Bot Golem](/hardware/bot-golem/)
held, even by its own field, is in stasis too: its [robotics freezes](/devices/robotics/#held-in-a-field)
until it's let go and down, and its origin is carried with it. Holding itself, it's how a golem
goes up with its legs on (a tier 1's way up a cliff); its thrusters fly it too, but with its legs
off.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `field` |
| Where | Any expansion slot of a computer, an expansion hub, or a golem |
| `/dev` | `field0` (`field1` the next) |
| Reach | 16 blocks from its computer (a robot holding itself carries it along) |
| Power | Each tick it holds something, and each block it moves it, costs power (a server setting: see [Settings](/settings/#power-cost)) |
| Recipe | Ender pearl, chip, amethyst shard over three copper nuggets over three gold nuggets |

</div>

![A pig held up in an energy field: a translucent blue sphere round it](/assets/img/energy-field.png)
*A pig held in a field, two blocks up.*

## Where things are

Positions are in its computer's frame: `forward` out of its front, `right`, and `up`. On a block,
right is its own (as every face is named), as a robot's is. For a card in an [expansion
hub](/hardware/expansion-hub/), they're from the hub's middle and front. So a
program written for one computer works however the computer is turned.

The field holds one thing at a time. It lets go when told to, when what it holds is gone (it dies,
it's picked up), when it's moved out of reach, or when its computer has no power or stops its
program. What it held then falls.

A field outlasts its chunk: saved and loaded with the world, or unloaded and loaded again, it holds
on, and a move under way goes on. Loaded before what it holds, it takes hold of it as soon as that
loads too. Meanwhile its card still holds; a move it's given then ends `blocked` (with `name = ""`:
no one block to name, and the face it was to move toward). Its card's `release` always works, its
field loaded or not: loaded later, the field lets go. While its card's chunk isn't loaded, the field
holds what it holds where it is, a move waiting, till its card's back.
A move that meets a block stops there: its result says what was in the way.

The card does [one action at a time](/concepts/interrupts/#one-action-at-a-time): its `move`. A
`capture`, `move` or `release` given while a move runs waits (in mcos, its thread only) until
the move ends. `scan`, `get` and `stop` never wait:
a `stop` ends a move under way where it is, and the field holds on. To let go at once, `stop`, then
`release`.

It has two [queues](/concepts/queues/): `actions`, lossless, how each move went; and `events`, lossy,
the notices of what no program asked for (what it held gone, out of reach, or no power). A move given
with `actions` full is refused, `{why = "limit", of = "actions", max}`, until some are read (mcos waits
then).

## In mcos

With the [devices library](/mcos/devices-library/):

```lua
local devices = require("devices")
local card = assert(devices.open("field0"))
for _, thing in ipairs(card.scan()) do
  print(thing.name, thing.id)
end
if card.capture(2) then              -- what's nearest the point two ahead
  card.move(0, 0, 4)                 -- four up
  local done = card.next("actions")  -- waits until it's there, or something stops it
  print(done.ok, done.why or "")
  card.release()
end
```

From the shell, [`/sys`](/mcos/dev/#sys-the-devices-as-text) has its `state` (`idle`, `holding` or `moving`) and, in `held`, the `name`, `id` and
place (`at`: forward, right, up) of what it holds, `-` for nothing; and its methods, each called by writing its arguments:

```sh
cd /sys/class/field/field0
echo 2 > methods/capture         # what's nearest that point
echo 0 0 4 > methods/move        # four up
echo 3 0 2 > methods/moveTo      # to three ahead, two up
cat state held/name held/at
echo > methods/stop
echo > methods/release
echo self > methods/capture      # its own robot
```

Its methods are `/dev/field0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints how each move went, and when the field lets go by itself, until Ctrl+C. Here a move is
stopped by a stone ceiling, then the computer runs out of power:

```
$ evtest field0
Device: field0, type field, id:d81f3e67-...
Queues: actions (lossless), events (lossy)
Testing ... (interrupt to exit)
2 actions event=move action=1 call.args.1=0 call.args.2=0 call.args.3=5 call.progress.1=0 call.progress.2=0 call.progress.3=2 face=up name=minecraft:stone ok=false why=blocked
3 events event=notice condition=missing message="power required" part=power why=fault
```

The fields are the ones in [Results and notices](#results-and-notices). A `capture` and a `release` answer whoever calls
them, so they aren't printed.

## Methods

`scan`, `capture`, `move` and `moveTo` need something to project its field from: a card with none (not in a
computer or a robot) fails them with a fault, `{why = "fault", condition = "missing", part =
"projector", message}`.

### scan([range]) → list

What's within `range` (16 at most) of its computer, nearest first: creatures (players too) and items,
a list of things in the same shape as a [robot's `scan`](/devices/robotics/) gives them, each
`{kind = "entity", name, id, at}`: what it is (`name`, its registry id), its own `id` (for
`capture`), and where it is (`at`, `{forward, right, up}` in its computer's frame).

### capture(target | forward[, right[, up]]) → name, or nil and why

Holds a creature or an item: `target` an `id` from `scan` or `"self"` (a robot holding itself, legs
and all), or a point, `forward[, right[, up]]`, given as `move` takes one (`field.capture(3, 0, 1)`),
the nearest thing within a block and a half of it. Answers its name.
Fails with `{why = "bad_state", of = "hold", value, expected = "empty"}` (it holds something
already, `value` its id), `{why = "not_found", kind = "entity", value}`
(nothing near the point, `value` the point; or no such creature, `value` its id), `bad_argument`
(`expected = "id"`: not an id), `{why = "limit", of = "reach", max = 16}` (out of its reach: 16 blocks), `{why = "bad_state", of = "entity",
value, expected = "free"}` (another field holds it, `value` its id), or in a block, `{why = "denied", reason = "not_a_robot", value = "self"}`.

### move(forward[, right[, up]]) → action, or nil and why

Moves the field by that much, never through blocks. It answers at once, with its number; its
result, `move`, says how it went: `ok`, or not and why (`blocked`; `stopped`; or why it let go, as
its notice says: `lost`, `blocked`, `fault`). Blocked, two fields say by what: `name`, the block
in its way, its registry id (`""` when no one block can be named: past its reach, or what it holds
not loaded), and `face`, the side of what it holds that met it, in its
computer's frame (`front`, `back`, `left`, `right`, `up` or `down`; a case's front, or a robot's
heading), the side that was hit, not the way the move was mostly going:
`{event = "move", action = 5, ok = false, why = "blocked", name = "minecraft:stone", face = "up", call = {args = {0, 0, 5}, progress = {0, 0, 2}}}`:
its `call` the move's arguments as given and `{forward, right, up}` it moved, as a stopped move's
has. A move that would take what it holds past its reach (16 blocks from its computer, unless it
holds its own robot) is blocked at once, nothing moved, `name = ""` and `face` the side of what it
holds that meets the reach's edge (the way out from its computer there). Fails at once with `{why = "bad_state", of = "hold", value = "",
expected = "holding"}`.

### moveTo(forward[, right[, up]]) → action, or nil and why

Moves the field so that the middle of what it holds is at that place in its computer's frame, one left out being 0: the
place [`get`](#get--state-name-id-at) and `scan` give as `at`. `card.moveTo(3, 0, 2)` puts a pig three ahead and two up, wherever it was caught. It goes
straight there, never through blocks, and ends and fails as [`move`](#moveforward-right-up--action-or-nil-and-why) does; its result is named `moveTo`, and its
`call`'s `progress` is where it got to.

### release() → true

Lets what it holds go: it falls from where it is. Given during a move, it waits
for the move to end. To let go at once, `stop` first.

### stop() → true

Ends a move under way at once, where the field is: its result, `move` or `moveTo`, is `ok = false`,
`why = "stopped"`, with its `call` (`{args, progress}`: the move's arguments as given, and how far
it got). The field holds on to what it holds. It never waits.

### get() → {state, name, id, at}

What it's doing (`idle`, `holding` or `moving`), and what it holds, as `scan` gives it: what it is
(`name`), its own `id`, and where it is (`at`, `{forward, right, up}` in its computer's frame). Idle, it's its `state` alone:

```lua
local holding = {state = "holding", name = "minecraft:pig", id = "003f7dcf-…", at = {forward = 2, right = 0, up = -0.1}}
local idle = {state = "idle"}
```

### sync() → boolean

Whether it's idle: `true` when no action of its own is under way, else `false`. At the board
it answers at once; in mcos it waits until it's idle, as [`devices.sync`](/mcos/devices-library/) does. How its
actions went is in its results.

## Results and notices

| Queue | `event` | Other fields | When |
|---|---|---|---|
| `actions` | `move`, `moveTo` | `action`, `ok`, `why` (and `name`, `face` when it's `blocked`; `name`, `id`, `at` when it's `lost`; `call` unless it's `ok`) | a move ended: `ok` true when it got there; else why (`blocked`, `stopped`, or why it let go of what it moved, as its notice says: `lost`, `blocked`, `fault`) |
| `events` | `notice` | `why = "lost"`, `name`, `id`, `at` | what it held is gone (it died, it was picked up, it went through a portal): what it was, its own id, where it last was in its computer's frame; a move under way ends `lost` first |
| `events` | `notice` | `why = "blocked"`, `name = ""`, `face` | what it held went past its reach, and it let go: the side of it past the edge; a move under way ends `blocked` first |
| `events` | `notice` | `why = "fault"`, `condition = "missing"`, `part = "power"`, `message` | its power ran out, and it let go; a move under way ends the same `fault` first, with its `call` |

`events` full, the oldest goes, and the next one read says how many did, `lost`. A result is never
dropped.

## Example

Lift the nearest player a floor or two, and set them down on the edge above:

```lua
{% include field-lift.lua %}
```
