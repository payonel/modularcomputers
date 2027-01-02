---
title: Robotics device
section: Devices
order: 155
---

A robot's robotics device is its body's motors: soldered onto a [Bot Golem](/hardware/bot-golem/)'s
board, it's the only way the golem moves and acts. It walks to a point relative to the robot, turns
it, and stops it; it senses the six spaces round it; and it works with what's in the robot's hand:
uses it on a space (places a block, opens a door, presses a button), breaks blocks and hits mobs
with it, and moves items in and out of a container. It says how each went.

Every face is named in the robot's own frame: `front`, `back`, `left`, `right`, `up` and `down`, its
left and right its own (as it turns and walks), and a block's direction it reads (a door's `facing`)
is in that frame too. It always knows how far it has come from where it was set down, as a real
robot's odometry does: its [position](#where-it-is-its-position). It can't tell where in the world
that is, or which way north is, until a program tells it.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `robotics` |
| Where | Soldered onto a bot golem's last expansion lane (`exp:3`) |
| `/dev` | `robotics0` |
| Power | Each block walked, each turn, and each action with its hand costs power, one refused nothing (a server setting: see [Settings](/settings/#power-cost)) |

</div>

## One command at a time

The device does one thing at a time, as a real robot's controller runs one motion: its methods are
**commands**, and a command given while an action runs waits for it. In mcos only the thread that gave
it waits (a blocking call's way); the program's other threads and processes go on. So a program
gives its moves in order and they happen in order, and more work at once means
[threads](/mcos/threads/): one walks the robot while another watches a sensor.

A command that runs over time is an **action** (a walk, a flight, a turn, a landing, a swing). It
answers as soon as it has started, with its number, and ends in a **result** named after it, with that
number: `{event = "walk", action = 42, ok = true}`, or `ok = false` and why
(`{event = "walk", action = 42, ok = false, why = "blocked", name = "minecraft:stone", face = "front", call}`).
Any other command answers at once with what it read or did, and has no result.
[`devices.sync`](/mcos/devices-library/) waits until the robot is idle (before a field picks it up,
say), and its results say how each action went. A failure ends that action only: the next one runs as
any would.

Three methods never wait: `get` (what it's doing now, and where it really is), `stop` (it stops at
once), and `sync` (whether it's idle). Under the board's own calls, a command
given while an action runs is refused at once, `{why = "busy", id, queue = "actions"}`, doing nothing. An
action given while its results' queue is full is refused too, `{why = "limit", of = "actions", max}`, until
some are read. mcos waits for you ([One action at a time](/concepts/interrupts/#one-action-at-a-time)). A [crafting
card](/devices/crafting-card/)'s commands wait for the robot's moves too, but its craft is the
card's own: the robot is free while it crafts. A [piston card](/devices/piston-card/)'s wait the same way.

## Its queues

What the robot gives a program waits in two [queues](/concepts/queues/):

| Queue | Lossless | Holds |
|---|---|---|
| `actions` | yes | results: how each action went, and why not |
| `events` | no | notices: what happened to the robot that no program asked for |

So a storm of shoves never costs the result of a walk, and a program that only wants to know how its
walk went waits for that alone:

```lua
local devices = require("devices")
local robot = assert(devices.open("robotics0"))
local sid = assert(robot.walk(3))
local done = robot.wait(sid)  -- waits for it, whatever shoves the robot meanwhile
print(done.ok)
```

A program with the robot's file open to read is given every result, whoever gave the action, and must take them:
[Queues](/concepts/queues/#take-what-your-file-is-given-or-hold-others-up).

## Where each command goes from

Every command goes from where its last command left it, facing a right angle. `walk(1)` twice is
two blocks from where the first began, whatever happened between. Every move ends **squared**: on a
block's middle, whole blocks from its origin, a flight's height too (within a 4096th of a block).
A move that wouldn't is refused, `bad_argument` and the argument that wouldn't end squared, as
given: from a block's middle, `walk(4.4)` fails with
`{why = "bad_argument", argument = 1, value = 4.4, expected = "squared"}`. A face it doesn't know is refused
the same way, with `expected = "face"`.

What happens to it that no program asked for comes in its other queue, `events`, each a **notice**
(`{event = "notice", why = ...}`: a shove, a fall, a field's hold, or a pathfinding walk's way
blocked by something it didn't expect).

If something knocks it away from where its last command left it (a shove in the air, or a piston
on its legs), it **drifts**: it says so (`{event = "notice", why = "shove", drift}`, how far and how it's turned), once
the shove is over.
It doesn't go back by itself: it stays where it was put, and a program decides. `walk()` or
`fly()` takes it back to where its last command left it; `stop()` takes where it is as that point.
Its moves still measure from where its last command left it, never from where a shove put it, so a
series of moves ends the same however it was shoved: a flight goes straight from where it is to
its target, measured from that point, and so does a landing.

The commands that act where it is are **positional**, always: a turn, a swing, a scan and its
hand's actions act where its last command left it, never where a shove or a fall put it, and never
take it back there. Off that spot, a scan or a hand's action fails at once, `drifted`, doing
nothing; a turn or a swing starts, and ends at once, its result `drifted`, with its `drift`. On its
spot means in the same block as it (its middle's: half a block either way, up and down too),
facing the same right angle: a shove that keeps it there changes nothing a positional command does.
`position` gives where its last command left it; `get` gives where it really is, and its drift.
`setPosition()` makes where it is its new origin, there and then.

A fall it didn't ask for, on its legs (a block gone from under it, a trapdoor it opened, a piston
off a ledge), isn't a drift: it says so as it begins and as it lands, one notice each time,
`{event = "notice", why = "fall", drift, below}` (how far it is off where its last command left
it, and the block under it then, as it is), and while it falls it's
busy (`falling`), its commands waiting, but for its flights: a tier 2 catches itself on its
thrusters, its legs dropped to fall on without it, `fly()` taking it back to where its last command
left it. To catch it where it is, `stop()`, then `fly()`: the stop takes where it is as that point
(it goes on falling), and the flight holds it there. A caught fall has no landing to say: its
flight's result says it. Landed, its `drift` is the drop (`{x = 0, y = -5, z = 0, heading = 0}`,
five down). A fall moves where its last command left it nowhere: to go on from where it landed, a robot
digging down calls `stop()` there.

`stop` stops it at once, where it is: no centering, no squaring up. The action running ends
`stopped`. A command still waiting its turn in mcos isn't the robot's yet, so it goes next: to stop a robot
another program drives for good, end that program first. Where it is becomes where its last command left it, a
command running or not: the only thing that moves that point but a command. Its next command goes on from exactly where it stopped,
on its legs as in the air (in the air it hovers there), its heading the nearest right angle. Where
that is depends on when the stop came, so a move from there must still end squared: stopped
0.6 on from a block's middle, `walk(4.4)` reaches the fifth, and `walk(4)` is refused. `walkTo` and `flyTo` go to an exact
place whatever the stop did.

An action under way when its world is saved goes on after the load: given again as it was, from
where its last command left it, it ends where it would have (a break going on from as far as it
had got), its number the one its call answered. Only one that can't go on (its legs gone meanwhile,
say) ends `{event = <method>, ok = false, why = "interrupted", call}`.

## Held in a field

Held in an [energy field](/devices/energy-field-card/), any field, its own too, a robot is in
stasis, as any creature is: its robotics freezes. What it was doing pauses (a block it was breaking
too: no tools in a field, and the break goes on, from as far as it got, once it's let go), a new
action (a walk, a flight, a turn, a landing) is taken and waits in stasis, nothing
said, then goes once the field lets it go and it's down; one that answers at once (a scan, its
hand's work, a swing) fails `held` (`{why = "held", id, queue = "events"}`: the robot's notice as
it's let go ends the wait); and `stop` still works, ending an action waiting. It says so, one notice each time:
`{event = "notice", why = "held", id}`, `id` the field's own as it takes hold, and `""` once it's
let go and down: nothing holds it. Only its
robotics is held: the robot's body can't act, but its other devices go on (its computer runs, its
sensors sense, a [crafting card](/devices/crafting-card/)'s craft under way finishes); a command
whose actor is the robot waits, the crafting card's too, as the robot is what works it.

The field's carry is no move of its own, so its odometry never sees it: when it's down again, its
origin has moved with it, and `position` reads as before. Like a robot picked up and set down
elsewhere, it has to be told where it is (`setPosition`) if that matters. Its own field
is how a tier 1 golem gets up a cliff: [the tree job](/hardware/bot-golem/) is carried up one, feeling its way
with the field's moves (it can't look while it's held), and set down on the ledge.

In [mcos](/mcos/), a command waits
until the robot is let go. So a program that holds its
own robot releases it before it calls `scan` or works its hand: called first, the call waits for a
`release` the program never comes to (unless another of its [threads](/mcos/threads/) does it).

## In mcos

A program uses it through the [devices library](/mcos/devices-library/), as a table of its [methods](#methods):

```lua
local devices = require("devices")
local robot = assert(devices.open("robotics0"))
robot.walk(3)
robot.turn("left")                  -- waits for the walk to end, then turns
local sid = robot.swing("front")
local done = robot.wait(sid)        -- how the swing went, waiting for it
print(done.event, done.ok, done.why or "")
print(robot.get().state)            -- what it's doing now: this never waits
```

From the shell, [`/sys`](/mcos/dev/#sys-the-devices-as-text) has what it's doing and where it is, and its methods, each called by writing its
arguments to its file:

```sh
cd /sys/class/robotics/robotics0
cat state                 # idle, walking, turning, breaking, flying, hovering, landing, falling or held
cat position              # x y z heading
echo 3 > methods/walk
echo left > methods/turn  # waits for the walk to end
echo > methods/stop
cat methods/fly           # what a method takes, and does
```

| File | Says |
|---|---|
| `state` | what it's doing, a word |
| `legs` | whether it has its legs on |
| `position` | where it is: x, y, z and heading. Written, it's `setPosition`'s call |
| `planned` | where its last command left it, the same way |
| `drift` | how far it is from there, all 0 when it's there |
| `pathfinding` | whether its moves find their way round things: write `true` or `false` |

`/dev/robotics0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) are the same methods, for a program that waits for several things at
once; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints how each of the robot's actions went, and what happens to it that no program asked for, until
Ctrl+C. Start it with `&` to drive the robot from the same shell:

```
$ evtest robotics0 &
Device: robotics0, type robotics, id:4f0c2a9e-...
Queues: actions (lossless), events (lossy)
Testing ... (interrupt to exit)
2 actions event=walk action=1 ok=true
4 actions event=turn action=3 ok=true
6 actions event=walk action=5 call.args.1=5 call.progress.1=0 call.progress.2=0 call.progress.3=0 face=front name=minecraft:stone ok=false why=blocked
7 events event=notice drift.heading=90 drift.x=1.0 drift.y=0.0 drift.z=0.0 why=shove
```

That's a walk and a turn done, a walk stopped by stone in front of it, and a shove a block to its left that
turned it to its right. The fields are the ones in [Results](#results) and [Notices](#notices). It takes nothing from
the program driving the robot. [/dev](/mcos/dev/#a-robot) explains the sample and has the same in Lua.

## Its hand

The golem holds one item in its hand, in the hand slot of [its view](/hardware/bot-golem/) (right
of its board, under its buttons), and has an off hand under it. What it does with it is what a player does: the game's own interactions,
through a player standing where it is and looking at the space. A block placed, a door opened, a
bucket filled, a lever flipped, wool sheared from a sheep: each as a player's right click. It breaks
a block as a player does with what it holds (a pickaxe for stone, an axe for wood; the wrong tool
may drop nothing), and the tool wears. A hit on a mob does the weapon's damage, as strong as a
player's swing: full strength once the weapon has recovered.

What a broken block drops is caught: into the robot's storage (a [crafting card](/devices/crafting-card/)'s)
first, else its off hand catches it, in the background (when it's empty, or holds the same). What it
can't catch stays in the world, and the swing's result says so (`kept`, `dropped`), so
a program knows from the one item. Anything the hand is given besides (a filled bucket from a stack
of empty ones) is caught the same way. `swap` puts what the off hand caught in its hand, to store or
use.

It uses its tools on its legs and in the air: on its thrusters it works as a player off the ground
does (the game's rules for that: a block breaks more slowly). In a field it uses none at all. On its
legs it presses pressure plates and trips tripwires, as anything walking does.

## Methods

### walk(forward[, right[, up]]) → action

Walks `forward` the way it faces, `right` to its right (negative: its left), its elevation changing
by `up` whole blocks, from where its last command left it, facing as it was. It must end squared,
on a block's middle: from one, whole numbers do; after a stop between blocks, the rest of the way
does. How it gets there is below ([Walking](#walking)). With no arguments it walks back to where
its last command left it. Its result, `walk`: `ok`, or not and why, on the middle of the
last block it reached. It goes as far as it's told: nothing in the robot limits a walk's length. It fails with `bad_argument` (`expected =
"squared"`: it wouldn't end squared), or with a fault, `part = "legs"` missing (on its thrusters).

### walkTo([x[, y[, z]]]) → action

Walks, as `walk` does, to the block at `x`, `y`, `z`: whole numbers, as `position` gives them, each
0 when not given. With no arguments it goes to its origin. Its result: `walkTo`. Fails with
`bad_argument` (`expected = "integer"`) for a number that isn't whole (`walkTo(2.5)`).

### turn(way) → action

Turns a right angle in place: `"left"` or `"right"`, or two, `"around"`, from the heading its last
command left it. How fast it turns is a server setting (see [Settings](/settings/#robot)).
Its result: `turn`. It fails with `bad_argument` (`expected = "way"`) for anything else.

### turnTo(heading) → action

Turns in place, the shorter way, to face a heading: a right angle in degrees, as `position` gives it (`0`, `90`,
`180`, `-90`; `270` is `-90`). It's the robot's own heading, so it's the world's once it's been told
[the way it faces](#where-it-is-its-position): `turnTo(180)` is then north. Facing it already, it doesn't turn, and its
result comes all the same. Its result: `turnTo`. It fails with `bad_argument` (`expected = "right_angle"`) for any
other angle.

### stop() → {x, y, z, heading}

Stops what it's doing at once, where it is, with no centering (flying, it hovers there; a block it
was breaking is left as it is): the action running ends, `stopped` (see [Stopped](#stopped)). With nothing running, no
result. A fall isn't something it's doing, so `stop()` lets a fall go on. Where it is becomes where
its last command left it, either way: its next command goes on from exactly there (its heading the
nearest right angle), no squaring first; falling, a `fly()` then catches it there. Never waits.
Answers where it stopped, as `position` gives it.

### position() → {x, y, z, heading}

Where its last command left it, in blocks, and the way it faced there, in degrees, as [the game's own
coordinates](#where-it-is-its-position) go. It takes its turn, behind the action running, so it gives
where that one left it. Where it is now, a shove included, is `get`'s.

### setPosition([x[, y[, z[, heading]]]]) → true

Says where it is now, in whole blocks, and the way it faces: `heading` is 0 for south, 90 for west,
180 for north and -90 for east. Each is 0 when not given, so `setPosition()` is
`setPosition(0, 0, 0, 0)`. `position` then gives exactly these numbers, in this dimension. It moves
onto its block's middle and turns to the nearest right angle first. `setPosition(120, 64, -300, 180)`
says "I'm at 120, 64, -300, facing north". Fails with `bad_argument`: `expected = "integer"` for a
coordinate, `"right_angle"` for the heading.

### setPathfinding(on) → true

Whether its walks and flights find their way round what's in their way (a walk keeps to its line
and comes back onto it; see [Walking](#walking)) or go straight and stop at it, the default. Either
way it never turns as it goes. It's kept through reboots, and off again when the golem is picked
up. `get` says which.

### getLabel() → label

The robot's label, `""` when it has none. It answers at once, whatever the robot is doing.

### setLabel([label]) → true

Gives the robot a label, text of up to 50 characters, or none (`""`, or nothing given). It's the robot's name in the
world, which a name tag or an anvil gives it too, and its item's when it's picked up. It's the robotics device's
[label](/devices/#labels), so `label robotics0` and `/sys/class/robotics/robotics0/label` show it and set it
as well. What the robot is doing goes on. Fails with `limit` (`of = "label"`, `max`) when it's too long, and
`bad_argument` (`expected = "printable"`) for a control character.

```lua
local devices = require("devices")
local robot = assert(devices.open("robotics0"))
robot.setLabel("lumberjack")
print(robot.getLabel())        --> lumberjack
```

### scan([face]) → things, or {face = things, ...}

Every thing in the space at a face, a list, or with none, the six spaces at once by face, a list
each, the same shape as the [energy field card](/devices/energy-field-card/)'s `scan` gives. The
space's creatures and items come first, then its own block, always one (air is one too). Every
thing has a `kind`, its `name` (what it is: its registry id), its `id` (its own: `""` for a block,
which has none) and `at` (where it is, `{forward, right, up}` in its own frame), and its kind's own
fields:

| `kind` | Its own fields |
|---|---|
| `entity` | none more: `name` is a creature's (`minecraft:pig`) or an item's (its item's) |
| `block` | `state` (its properties: `{axis = "y"}`, a door's `{facing = "back", open = false, ...}`, directions in its frame), `hardness` (-1: unbreakable), `solid` (it can't walk through it), `container` (its slots; 0, not a container), `fluid` (when waterlogged; `""` when not) |
| `fluid` | `amount` (1 to 8), `source` (`name` the fluid's: `minecraft:water`) |
| `air` | none more (`name = "minecraft:air"`) |

```lua
local things = {
  {kind = "entity", name = "minecraft:bat", id = "5f0c…", at = {forward = 1, right = 0.2, up = 0.4}},
  {kind = "air", name = "minecraft:air", id = "", at = {forward = 1, right = 0, up = 0}},
}
```

### held([hand]) → item or nil

What its hand holds (`hand` is `"main"`, the default, or `"off"`; anything else fails with
`bad_argument`, `expected = "hand"`): `{name, count, maxCount, damage, maxDamage, label}`, every field
always there (`maxCount` the most a stack of it holds, 16 for ender pearls; `damage` and `maxDamage` 0 for what doesn't wear; `label` `""` when it isn't named), or
nil.

### swap() → true

Swaps what its hands hold, as a player's swap key: its main hand works, its off hand catches.

### use(face) → what, or nil and why

Uses what it holds on the space at a face, as a player's right click. A mob there is used on first
(shears on a sheep); then a block there is clicked on its face toward the robot (a door, a button,
a lever, a log stripped with an axe); an empty space gets what it holds placed into it, against a
neighbouring block, or with nothing to place against, what it holds is used the way it looks (a
bucket into water). Answers `"placed"` or `"used"`, or `"nothing"` when the game does nothing with it (an empty hand on
stone, as a player's click does nothing); fails with
`{why = "not_found", kind = "block", value = the face}` (nothing there, or nothing to place against).

### swing(face) → action, or nil and why

Swings what it holds at a face, as a player's left click (in the air, as a player off the ground):
an action, and every swing ends in its result, whatever it met. A creature there is
hit, and it ends at once; air (or a fluid) there, there's nothing to hit, and it ends
at once too. Else the block there is hit, then breaks, the action running till it's broken. What a player's
hit does, its hit does: a note block plays, and a dragon egg jumps away (the swing ends `lost`). Fire is put out.
It breaks a place, as a player's swing does: another block pushed into it, the break goes
on into that block at its own pace; another item put in its hand, the break starts again with it, with a hit;
held in a field, it pauses, and goes on once let go. Its result, `swing`: `ok`, and its `result`,
`{kind, name, id, kept, dropped}`: what it met, as a scan names a thing (`kind` `entity`, `block`,
`fluid` or `air`), and of what a broken block dropped, how many it `kept` (caught: its storage
first, else its off hand) and how many it `dropped` into the world (both 0 for a creature or air):

<!-- lua-fragment -->
```lua
{event = "swing", action = 7, ok = true, result = {kind = "block", name = "minecraft:oak_log", id = "", kept = 1, dropped = 0}}
{event = "swing", action = 7, ok = true, result = {kind = "entity", name = "minecraft:zombie", id = "5c1e…", kept = 0, dropped = 0}}
{event = "swing", action = 7, ok = true, result = {kind = "air", name = "minecraft:air", id = "", kept = 0, dropped = 0}}
```

Or not and why: `lost` (air there now: what it
was breaking gone, `{why = "lost", name, id = "", at}`, its name, no id as a block has none, and
where it was, `{forward, right, up}` from where its last command left it), or `unbreakable` (the
game won't let it be broken: bedrock, or a place protected from breaking, as a player's break
there finishes its cracks and the block stays; the same fields, `{why = "unbreakable", name, id =
"", at}`), or `drifted`, `stopped`, `interrupted` or a `fault` (see [Results](#results)); each with its
`call`, its `progress` the break so far, 0 to 1.

### contents([face]) → list, or nil and why

What the container at a face (in front, when none is given) holds (a chest, a barrel, a furnace, a chest minecart): a list of its
slots with something in, each `{slot, name, count, ...}` (slots from 1). It fails with
`{why = "not_found", kind = "container", value = the face}`.

### store([face][, count[, to]]) → true, 0 or false, remaining; or nil and why

Puts what it holds (or `count` of it) into the container at a face (in front, when none is
given), into its slot `to` or where it fits, as a hopper
would (a furnace takes fuel from its side, what it smelts from above). One answer says it all: `true,
0` when all it was asked to move went (an empty hand too), else `false` and how many of those are
left (the container is full, or won't take them there), so a program never has to look again to know. It fails (nil and why) with `not_found`:
`{why = "not_found", kind = "container", value = the face}` (no container there), or `kind =
"slot"` (no slot `to` in it).

### take([face][, slot[, count]]) → number, or nil and why

Takes items from the container at a face (in front, when none is given) into its hand: from `slot`, or the first it can take (the
same as it holds, when it holds something); all its hand can hold, or `count`. How many came: 0
when there were none it could take. It fails with `not_found`: `kind = "container"` (the face), or `"slot"` (the slot).

### fly(forward[, right[, up]]) → action

A tier 2 golem's: its thrusters' calls (`fly`, `flyTo`, `land`) fail on a tier 1 with
a fault, `part = "thrusters"` missing (it walks; its own [energy field](/devices/energy-field-card/) can still carry it).

Flies on its thrusters that far from where its last command left it, in its own frame, straight
there and never through blocks, fire, or a fluid other than water (it's blocked by it, its `name`
the fluid's block, `minecraft:lava`). It must end squared, as a walk does, its feet's height whole blocks
from its origin too (from a slab, `fly(0, 0, 1.5)`). If it stands on its legs, they're left standing where it was: the thrusters fire red beams from
their sockets. With no arguments, on its legs, it takes off where it stands and holds there; in
the air, it flies back to where its last command left it. On its thrusters it walks nowhere (a walk fails, a fault, `part = "legs"`), presses no pressure plates, and can be shoved (a `shove` notice; it stays where it was put); everything else it does as
on its legs, as a player off the ground does it (its tools, a block breaking more slowly), and its
other cards work. It pushes nothing out of its way (only a walk does): a creature, a player, a
boat, anything there stops it, as a block does ([things in its way](#things-in-its-way)). Its result, `fly`: `ok` (then it holds
there), or not and why (`blocked`, a block over it: `name = "minecraft:stone", face = "up"`; a
pig in front: `name = "minecraft:pig", face = "front"`). Its thrusters cost power each
tick they fire (a server setting: see [Settings](/settings/#power-cost)). It flies as far as it's told. Fails with `bad_argument` (`expected = "squared"`).

If its program ends while its thrusters hold it up, or its power runs out, it falls and powers off:
its torso lies on the ground, off, to be picked up as a Tier 2 Bot Golem Torso.

### flyTo([x[, y[, z]]]) → action

Flies, as `fly` does, to the block at `x`, `y`, `z`: whole numbers, as `position` gives them, each 0
when not given. Its result: `flyTo`. Fails with `bad_argument` (`expected = "integer"`).

### land([force]) → action

Comes down onto its legs, standing below where its last command left it however far down (within
three blocks to its side), and onto them: a move, so from that spot, getting there from wherever
it really is. A thing in its way down (a creature under it)
stops it, `blocked`, `face = "down"`, by the thing's type, and it hovers on: on its thrusters it
can't push. With
`force` (`land(true)`) and no legs there, it comes straight down onto the ground beneath it without
them, and stays running, its thrusters off. That's what a crash does, but safely and still on.
Legless, it walks nowhere; it flies again to fetch its legs and lands onto them. Its result, `land`:
`ok`, or not and why (`blocked`: with no legs below, or its legs gone as it came down, `face = "down"` and `name` what it found below instead of its legs; or coming down into fire or a fluid other than water, that block; it hovers there). With
`force` it comes down onto whatever ground is beneath it, however far; with nothing under it down
to the world's bottom (the End's void, a hole through the world), its result says so at once, blocked by the air below
(`name = "minecraft:air", face = "down"`), and it goes on hovering. On its legs already, it's landed: its result `ok` at once. A right click pops legs up
into an inventory, its own `use` too.

### get() → {state, legs, pathfinding, position, planned, drift}

Live, never waiting: what it's doing now (`idle`, `walking`, `turning`, `breaking`, `flying`,
`hovering`, `landing`, `falling` or `held`), whether it stands on its legs, whether it
finds its way round things, where it really is and where its last command left it (`planned`; each
as `position` gives it), and how far it's away from there (`{x, y, z, heading}`,
`heading` the degrees it's turned to the right, negative to the left; all 0 when it's there, and while an action of its own runs: it's on its way). It answers while a field
holds it too: a program can follow the carry.

### sync() → boolean

Whether it's idle: `true` when no action of its own is under way, else `false`. At the board
it answers at once; in mcos it waits until the robot is idle, as [`devices.sync`](/mcos/devices-library/) does. How its
actions went is in its results.

## Where it is: its position

A robot's position is `{x, y, z, heading}`, in the game's own coordinates, the ones the debug screen (F3)
shows: `x` grows to the east, `y` up and `z` to the south, in blocks, and the heading is the way it
faces, in degrees.

| Facing | `heading` | `walk(1)` |
|---|---|---|
| south | 0 | `z` + 1 |
| west | 90 | `x` - 1 |
| north | 180 | `z` - 1 |
| east | -90 | `x` + 1 |

It's what the robot believes, as a real robot's odometry is: what it does itself (walking, flying,
turning) moves it, and nothing else does. Set down, a robot believes it's at 0, 0, 0 with heading 0,
whichever way it really faces. So until it's told better, its `z` is how far forward it is from where
it was set down, and heading 180 is behind the way it faced then. That's enough to work from home and back.

To work in the world's coordinates, tell it where it is and the way it faces, with `setPosition`. The
numbers are the debug screen's "Block" line as you stand where it does, with the heading from the table
above, or all four are a [GPS card](/devices/gps-card/)'s:

```lua
local at = gps.get()
robot.setPosition(at.x, at.y, at.z, at.heading)
robot.wait(robot.walkTo(120, 64, -300))   -- the world's 120, 64, -300
robot.wait(robot.turnTo(180))             -- to face the world's north
```

- **Its origin** is the place its position is 0, 0, 0. It's where the golem was set down (on its
  block's middle), or where `setPosition` puts it. Each dimension keeps its own, made as it first
  comes there, so back in the overworld it has its old one again.
- **Where its last command left it** is what its next command goes from; `position` gives it. A
  shove moves it away for a while (`get`'s `drift`), never that.
- **It lasts**: through reboots, power cuts, shoves and saves. A field's carry takes its origin with it
  ([held in a field](#held-in-a-field)), all of it, a save while it's held too. It's lost when the golem is picked up (its item keeps no
  position): set down again, it has a new origin there.
- **Its heading is always a right angle**: a move begins by squaring it up, and
  ends by giving it back. A walk never turns: it strafes, even round things with pathfinding.

Places (`position`, `walkTo`, `flyTo`) are x, y and z; distances from the robot itself (`walk`, `fly`, where
a scan's things are) are forward, right and up, however it's turned.

## Walking

A walk goes **direct**: in a straight line from where its last command left it to where it's going,
across (its height changes only as the ground does), without turning, so `walk(3, 4)` goes along the
diagonal, not forward and then right, strafing as it goes. Its body is as wide as it is: every block
any part of it crosses on that line counts, so it never slips between two blocks that meet at a
corner. As it goes into each one it compares the floor there with the floor it stands on. Its
*elevation* is the block its feet are in, so a slab or a stair's lower half is the ground's
elevation.

**Without pathfinding** (the default) it keeps to its line, and the first thing on it that stops it
ends the walk:

- **Within its elevation it steps freely**: onto a slab, along slabs, over carpet.
- **Up an elevation** only while `up` is above where it is: a jump, at most one block at a time.
- **Down** only while `up` is below: at most 3 blocks at a time, as far as a player falls unhurt.
- **Never past `up`**, and never into fire or a fluid other than water ([below](#in-water-lava-and-other-fluids)).

It ends at exactly the elevation `up` asked, on the block's middle it was going to, or its walk
ends not `ok`, `blocked` (see [Blocked](#blocked)), on the middle of the last block it reached, by
what stopped it:

- **a step up** it wasn't to make, or more than a jump: the step's block, on the face that met it;
- **a drop** it wasn't to make, more than 3, or with no floor within its drop: the air it would step
  into (`minecraft:air`), on the face it was going toward;
- **a wall, a ceiling, fire, lava**: that block, on the face that met it;
- **a thing it can't push out of its way** ([below](#things-in-its-way)): the thing, by its type
  (`modularcomputers:tier1_bot_golem`, `minecraft:armor_stand`), on the face that met it;
- **there, but at another elevation**: above where `up` asked, the block under it, on its `down`;
  below, the air over it it couldn't rise into, on its `up`.

| From | To | `up = 0` | `up = 1` | `up = -3` |
|---|---|---|---|---|
| ground | a slab | walks | walks | walks |
| a slab | the full block beside it | blocked, `front` | jumps | blocked, `front` |
| ground | a block up | blocked, `front` | jumps | blocked, `front` |
| ground | the flat beyond | walks; ends blocked, `minecraft:air` on its `up`, if `up` wasn't met | | |
| ground | 3 down | blocked, `minecraft:air` | blocked, `minecraft:air` | drops |
| ground | 4 down | blocked, `minecraft:air` | blocked, `minecraft:air` | blocked, `minecraft:air` |

Off its line as a walk begins (shoved, and not told to take where it is), it walks back to where
its last command left it first, then along its line.

**With pathfinding** it still walks its line, the same line, drawn once as the walk begins, and
leaves it only to get round what's in its way. Its elevation is free on the way (a jump up, or a
drop of up to 3, wherever the ground goes); only the end's is `up`'s. Where something stops it, it
looks, from the last block's middle it reached, for the nearest way back onto its line past what
stopped it: a block whose middle is within a block of the line, farther along it, or the target
itself. How far it looks, in blocks of walking, is
a server setting: see [Settings](/settings/#robot); it gives up once a way would be winding enough to need more
looking than that range allows: it gets round walls and ledges, not mazes. Found, it goes that way,
then on along its line; not found, its walk ends `blocked`, on the last block's middle it reached,
`name = ""` (no one block to name) and `face` its face toward where it was going. A walk itself
goes however far it's told: only a search has a range.

It goes the way it found as it found it. If it meets something there it didn't expect (a block
placed in its way, a door shut, a thing it can't push), it says so, a notice, `{event = "notice", why = "blocked", name,
face, position}` (`position` where it stood as it met it, as `position` gives one),
and looks again from there, the same way: it goes on, or its walk ends blocked. Something on its
line it hadn't met yet isn't news: it just looks for a way round it. Its looking sees no things
(they move), so a thing it can't push, staying on its way, it meets again on the same way, a notice
each time, for as long as it stays: the program decides what to do (wait, `stop()`, go another way).
A field's carry moves its line with it (its frame), but not a way it found (that's round the
world's blocks, which didn't move): let go on one, it looks afresh from where it's set down, no
notice, and goes on.

It sees only the loaded world: land whose chunks aren't loaded is nothing to it, no floor to walk
on, so a walk into them ends blocked. A flight with pathfinding flies round things too, but finds
its whole way at once, within the same range: a flight with no way there that it can find is
blocked at once, before it takes off.

### Things in its way

Whatever the game lets be pushed (a creature, a player, a boat, a minecart) it pushes out of its
way as it walks, and walks on: aside, away from its line, to the side the thing is on (dead ahead,
to its right), or ahead of it when there's no room aside (a corridor). It pushes as the game moves
anything, by the game's collisions, so nothing is ever pushed into a block; a player gets it as a
push, as a hit's knockback is. What it pushes isn't a shove of its own: it stays on its line, and
says nothing of it.

What can't be pushed stops it as a block does: another bot golem standing (nothing shoves one but a
piston, a walking one included), an armor stand, a golem's legs, a boat or a minecart with a rider,
anything held in a field; and so does what it pushes that has no room to go (a pig pushed into a
corridor's end). Its walk ends `blocked`, `name` the thing's type (its registry id:
`modularcomputers:tier1_bot_golem`, `minecraft:armor_stand`, `minecraft:pig`), `face` its own that
met it, on the last block's middle it reached. Two golems walking into each other are both
blocked. What's only in its space and no body to it (a dropped item, an arrow) it walks through,
as anything does.

Only a walk pushes: it needs its legs. On its thrusters (a flight, a landing) it pushes nothing,
and whatever is in its way stops it, a pig as much as another golem: its move ends `blocked`,
`name` the thing's type (`minecraft:pig`), `face` its own that met it (`down` for a creature under
a landing), and it hovers there. Off its legs it never pushes anything, not even the game's gentle
crowding: a creature pressed against it while it hovers can push it, and it doesn't push back. A
field's carry moves through things, as it always has.

### In water, lava and other fluids

Water is air to the robot. It doesn't float or swim, and no current pushes it: it sinks through
water as it falls through air, walks along the bottom, and comes out the far side. Its hand works
under water as on land. Every other fluid, lava or another mod's, stops its moves, as fire does: a
walk, a flight or a landing into one ends blocked by it (`name = "minecraft:lava"`), and no way
pathfinding finds goes through one. Nothing harms it, so lava it falls into doesn't burn it.

## Results

Each is in the `actions` queue, with its own number, `seq`, and its action's, `action` (the examples
here leave them out).

### Blocked

A move a block or a thing stopped (`walk`, `walkTo`, `fly`, `flyTo`, `land`) ends with `why = "blocked"`, and
three fields beside it, the same for every one:

| Field | What it is |
|---|---|
| `name` | the block in its way, its name (its registry id: `minecraft:stone`, `minecraft:fire`), or the thing that stopped it, its type's (`minecraft:armor_stand`; on its thrusters, any thing: `minecraft:pig`); `""` when no one block can be named (never `nil`) |
| `face` | the face of the robot that met it, its own: `front`, `back`, `left`, `right`, `up` or `down`. It's the side that was hit, not the way the move was mostly going: a flight sliding along a wall on its right met it on its `right` |
| `call` | the action cut short: see below |

```lua
local event = {event = "walk", ok = false, why = "blocked", name = "minecraft:stone", face = "front",
  call = {args = {3}, progress = {1, 0, 0}}}
```

### Stopped

An action a `stop()` cut short ends `{event = <method>, ok = false, why = "stopped", call}`, and
nothing else: always a result, never a notice.

### Fault

A command it can't do for want of a part of itself is refused `false, {why = "fault", condition =
"missing", part, message}`: `part` is `"legs"` (a walk on its thrusters), `"thrusters"` (a tier 1's
flight), `"body"` (a robotics device with no robot body to move) or `"position"` (a body that keeps
no position, for `walkTo`, `flyTo`, `position` and `setPosition`), and `message` says so in words (`"legs required"`: for a person to read, never to parse).
An action given while a field held it, and refused once it's let go, ends in the same shape instead:
`{event = <method>, ok = false, why = "fault", condition = "missing", part = "legs", message, call}`.

### Drifted

A turn or a swing given off its spot (see above) ends at once
`{event = <method>, ok = false, why = "drifted", drift = {x, y, z, heading}, call}`: its
`drift` how far it is off where its last command left it, and how far it's turned from
the way it faced there (degrees to the right, negative to the left: a robot only turned has all but `heading` 0).

### Call

Every result that isn't `ok` (blocked, stopped, drifted, lost, unbreakable, interrupted, or a fault)
says the action it cut short: `call = {args, progress}`.
`args` are the action's arguments as the program gave them (`walk(20)` is `{20}`); `progress` is
how far it got, in their terms:

| Action | `progress` |
|---|---|
| `walk`, `fly` | `{forward, right, up}` done, from where its last command left it, in its own frame as it began |
| `walkTo`, `flyTo` | where it got to, `{x, y, z}` |
| `turn` | degrees turned |
| `turnTo` | the heading it's at |
| `land` | blocks come down |
| `swing` | how far the block's break got, 0 to 1 |

A walk's `args` less its `progress` is the rest of the way: `walk` given that goes on to where it
was going.

### Every result

| `event` | Other fields | When |
|---|---|---|
| `walk`, `walkTo`, `fly`, `flyTo`, `turn`, `turnTo`, `land`, `swing` | `ok`, `why` (`blocked`: and `name`, `face`; `lost` and `unbreakable`: and `name`, `id`, `at`; `drifted`: and `drift`; `fault`: and `condition`, `part`, `message`; `stopped`; `interrupted`; every one with its `call`), `result` | that action ended: `ok`, or not and why (`stopped` when a `stop` cut it short; `interrupted` when a world's save cut it short and it couldn't go on after the load); a swing's `result` is `{kind, name, id, kept, dropped}` |

## Notices

What no program asked for, each `{event = "notice", why = ...}` in the `events` queue:

| Notice | Other fields | When |
|---|---|---|
| `why = "shove"` | `drift` (`{x, y, z, heading}`) | something knocked it away from where its last command left it, or turned it there, once the shove's over: it stays where it was put |
| `why = "fall"` | `drift`, `below` (a block's id) | a fall it didn't ask for, on its legs, as it begins and as it lands (a caught fall: its flight's result says it); its `drift` then, and the block under it then, as it is |
| `why = "held"` | `id` | a field took hold of it (`id`: that field's own; its robotics paused), and again once let go and down (`id = ""`: its robotics back, its origin carried) |
| `why = "blocked"` | `name`, `face`, `position` | a pathfinding walk, going the way it found, met something that way didn't expect (`name` the block, `""` when no one block can be named; `face` its own that met it; `position` where it stood, as `position` gives one): it looks again for a way back onto its line, and goes on or ends blocked |

`events` is lossy: when it's full the oldest goes, and the next one read says how many did, `lost`.
`actions` never drops one. With no program running on its board it takes no data: what waits in its
queues goes, and it stops.

## Examples

Walk to a point and say how it went:

```lua
{% include robotics-goto.lua %}
```

Fly up on its thrusters, look round, and land back on its legs:

```lua
{% include robotics-fly.lua %}
```

Walk somewhere and back home with `walkTo`:

```lua
{% include robotics-home.lua %}
```

A robot's moves in a thread, while the main thread goes on with other work:

```lua
{% include threads-robot.lua %}
```

Walk round a square, each move waiting for the one before:

```lua
{% include robotics-square.lua %}
```

Look round, from one scan:

```lua
{% include robotics-look.lua %}
```

Dig a tunnel with the pickaxe it holds, breaking and walking in:

```lua
{% include robotics-dig.lua %}
```
