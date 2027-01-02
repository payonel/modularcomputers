---
title: Crafting card
section: Devices
order: 157
---

A crafting card is storage and a 3x3 crafting grid on a card. In any computer you craft with it
by hand, in its own tab of the computer's view. In a robot, programs craft with it too, and move
its items to and from the robot's hand, containers round it, and the world. What the robot breaks
goes into its storage.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `crafting` |
| Where | Any expansion slot of a computer or a [Bot Golem](/hardware/bot-golem/) |
| `/dev` | `crafting0` (`crafting1` the next) |
| Slots | 1 to 9 its grid (rows left to right, top to bottom), 10 to 25 its storage |
| Power | Each craft, and each move, costs power, one refused nothing (a server setting: see [Settings](/settings/#power-cost)) |
| Recipe | Crafting table, chip, chest over three copper nuggets over three gold nuggets |

</div>

Its slots are on the card itself: take the card out and its items go with it, into another
computer or robot.

## In its computer's view

Each crafting card in a computer gets a tab (a little crafting grid) in the button column right of
every view, under the view buttons (and under a golem's hands), in its screen view too. Click it to
open the card, left of the board in the bus order panel's place, its tab ringed in yellow: its grid,
what the grid makes, and its storage, as a crafting table's. The parts view's button (the
motherboard) brings the bus order back. Take what it makes as from a crafting table (Shift-click makes
as many as it can). A tab in the screen view opens the parts view with that card open.

![A golem's view with its crafting card's tab open: planks in its grid, four sticks as its result, logs in its storage](/assets/img/crafting-card.png)
*A golem's crafting card, its tab open: two planks make four sticks.*

A golem with a crafting card carries a tiny chest on its back.

## Robotics needed

Programs work the card only in a robot: crafting and moving its items need a robot's
robotics to do the work. In a case, or an expansion hub, every method but `stop` and `sync` fails with a fault,
`{why = "fault", condition = "missing", part = "robotics", message}` (the card's details, with Shift
held, say so); its tab still works by hand.

Its methods are [commands](/devices/robotics/#one-command-at-a-time) that come after the robot's:
each waits while the robot is doing something else (a walk, a swing), and a robot held in a field
waits until it's let go, so what a program does at a chest comes after its walk there. Its face
actions (`drop`, `store`, `take`, `pickup`) act where its last command left the
robot (positional, always): off that spot, after a shove or a fall, they fail at once, `drifted`,
doing nothing, and the program takes it back (`walk()`, `fly()`) or takes where it is (`stop()`). A craft costs the robot nothing: once started it's the
card's own work, and the card is busy until it's crafted (its next command waits for it) while the
robot is free to walk and act. A field holding the robot holds its robotics only: a craft under way is the
card's, and goes on, but the robot is what works the card (a case has none), so every command the
card is given waits until the robot is let go. Its `list` (its own
slots) and `stop` never wait. At the board a refusal names the device, and its queue, whose news ends
the wait: the robot while it's busy (`false, {why = "busy", id = "id:<the robot>", queue = "actions"}`),
the card itself while it crafts.

How each craft went waits in the card's one [queue](/concepts/queues/), `actions`, which is lossless: a
craft given with it full is refused, `{why = "limit", of = "actions", max}`, until some are read (mcos
waits then).

## In mcos

With the [devices library](/mcos/devices-library/), in a robot:

```lua
local devices = require("devices")
local card = assert(devices.open("crafting0"))
card.take("front", nil, 2, 1)       -- two planks from a chest in front of it, into its grid: one over the other
card.move(1, 4, 1)
card.craft(1)                       -- waits for the robot's moves, then starts
local done = card.next("actions")   -- waits until it's crafted, or couldn't be
if done.ok then
  print(done.result.count, done.result.name)
end
card.drop("down")                   -- its whole storage: into a container below, or the world
```

From the shell, `items` in [`/sys`](/mcos/dev/#sys-the-devices-as-text) is what its slots hold, a line each (the slot, the item and how
many), and its methods are called by writing their arguments:

```sh
cd /sys/class/crafting/crafting0
cat items
echo > methods/drop              # everything in its storage, below
echo front > methods/drop
echo up 12 16 > methods/drop     # 16 from slot 12, the third of its storage, above
```

So a golem back from mining empties itself into a hopper under it in one line.

Its methods are `/dev/crafting0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints how each craft went, any program's, until Ctrl+C:

```
$ evtest crafting0
Device: crafting0, type crafting, id:96c3b8fd-...
Queues: actions (lossless)
Testing ... (interrupt to exit)
2 actions event=craft action=1 ok=true result.count=4 result.name=minecraft:stick
```

The fields are the ones in [Results](#results).
What's crafted by hand in the card's tab isn't printed, as no program asked for it.

## Methods

Faces are the robot's own: `front`, `back`, `left`, `right`, `up`, `down`; anything else fails with
`bad_argument` (`expected = "face"`). Where a face is optional, a container is in front of it and a
drop goes below it.

### list() → list

What its slots hold: those with something in, each `{slot, name, count, damage, maxDamage, label}`,
every field always there (as the robotics device's `held`).

### craft([count]) → action

Crafts what its grid makes, `count` times (1), what it makes going into
its storage. Once the robot's moves end it answers at once, with its number, and the card is busy until
it's done, its robot free (`devices.sync` waits for it). Its result,
`craft`: `ok` and its `result`, `{name, count}` (how many it made), or not and why, with its
`call`, `{args, progress}`: the count it was given, and the crafts it had done (crafts, not items).
Each craft of the count is checked as it comes, so one can fail partway:

| why | when |
|---|---|
| `missing_inputs` | its grid makes nothing: it's empty (used up partway, too), or no recipe matches it; `name` what its crafts made, `""` when none was made |
| `no_space` | no room for what it makes: its storage can't take it (or a leftover its grid can't take back, a milk bucket's bucket), so that craft isn't made and the grid is as it was; `name` what it would have made |
| `stopped` | its `stop()` |

`{event = "craft", action = 3, ok = false, why = "missing_inputs", name = "minecraft:stick", call = {args = {20},
progress = 10}}`: ten crafts of sticks done, then its grid made nothing.

A craft under way when its world is saved goes on after the load, as it was.

### stop() → true

Ends a craft under way at once: its result says `stopped`, with its `call` (the count asked, the
crafts done). Never waits; in
mcos it also ends every thread's wait to give the card a command (`ECANCELED`). The robot's own
`stop` leaves the card's craft alone.

### move(from, to[, count]) → number

Moves items from one of its slots to another (all, or `count`): how many went. Fails with
`{why = "bad_state", of = "slot", value = to, expected = "empty"}` when it holds something else, or
`{why = "bad_argument", argument, value, expected = "slot"}` for a slot that isn't 1 to 25.

### equip(slot) → true

Swaps one of its slots with what the robot holds.

### pickup() → number

Picks up the items lying round the robot (within a block and a half) into its storage: how many.

### drop([face][, slot[, count]]) → number

Drops items at a face (below, when none is given): all of a slot, or `count` of it, or with no slot
everything in its storage. A container there is filled first, the rest go into the world. It
answers how many went into the world: what the container took isn't counted (a hopper below that
takes them later isn't the robot's concern).

### store([face][, from[, count[, to]]]) → true, 0 or false, remaining; or nil and why

Puts items into the container at a face (in front, when none is given): from slot `from` (all, or
`count`), or with none everything in its storage; into the container's slot `to`, or where they fit.
One answer says it all: `true, 0` when all it was asked to move went (nothing to store too), else
`false` and how many of those are left (the container is full, or won't take them there). Fails with `{why = "not_found", kind = "container", value = the face}`
(no container there), or `kind = "slot"`, `value = to` (no such slot in it).

### take([face][, from[, count[, to]]]) → number, or nil and why

Takes items from the container at a face (in front, when none is given): from its slot `from`, or the
first it can; all, or `count`; into the card's slot `to` (its grid's too, to lay out a recipe), or
where they fit in its storage. How many came. Fails with `{why = "not_found", kind = "container",
value = the face}` (no container there), or `kind = "slot"`, `value = from` (no such slot in it).

### sync() → boolean

Whether it's idle: `true` when no action of its own is under way, else `false`. At the board
it answers at once; in mcos it waits until it's idle, as [`devices.sync`](/mcos/devices-library/) does. How its
actions went is in its results.

## Results

| `event` | Other fields | When |
|---|---|---|
| `craft` | `action`, `ok`, `result` (`{name, count}`); or `why`, its fields, and `call` (`{args, progress}`), on every one that isn't `ok` | a craft ended: the crafts asked for are made, or one couldn't be (why, and how many were made before it); `stopped` by its `stop` |

## Example

Turn the logs in a chest in front of the robot into planks, and put them back:

```lua
{% include crafting-planks.lua %}
```
