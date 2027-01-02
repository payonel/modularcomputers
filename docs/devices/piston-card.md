---
title: Piston Card
section: Devices
order: 152
---

A piston card gives a robot a [robotic piston](/devices/robotic-piston/): it pushes blocks on any of the robot's faces.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `actuator` |
| Address | An expansion slot path such as `exp:0` |
| Where | A [Bot Golem](/hardware/bot-golem/)'s card slots (in a case or a hub its moves fail) |
| Faces | The robot's, all six |
| Queues | `actions` (how each move went; lossless) |
| Power | Nothing at rest; every push, extend or retract costs power, more the more blocks it moves, and more in the air (a server setting: see [Settings](/settings/#power-cost)) |
| Recipe | Two pistons with a chip between them, over three copper nuggets over three gold nuggets |
| Sticky Piston Card | A slime ball above a piston card |

</div>

Its methods and their results are a robotic piston's, one for one: `push`, `extend`, `retract` and `sync`, as
[Robotic Piston](/devices/robotic-piston/#methods) describes them. The sticky card pulls back what's in front of
its arm as the arm comes in, as the sticky piston does.

## Robotics needed

The card works only in a robot, as it's the robot that pushes. In a case, or an expansion hub, `push`, `extend` and
`retract` fail with a fault, `{why = "fault", condition = "missing", part = "robotics", message}`.

Its moves come after the robot's: each waits while the robot is doing something else (a walk, a swing), and while
a field holds it. At the board the refusal names the robot, whose news ends the wait: `false, {why = "busy", id =
"id:<the robot>", queue = "actions"}`. Once an arm is moving, the robot is free and only the card is busy.

Faces are the robot's own. An arm moves from where the robot's last command left it; off that spot, after a shove or a
fall, the move ends at once, `drifted`, nothing moved, its `drift` the robot's. The program takes the robot back
(`walk()`, `fly()`) or takes where it is (`stop()`).

## An arm held out

An arm is out only while the robot stays where it is. A robot that walks, flies or turns, or is moved by anything
else, takes its arms in first, and so does one whose card is taken out. An arm that comes in this way pulls nothing, a
sticky one neither. An arm broken is only that arm: the robot is as it was, and can put it out again.

A robot isn't moved by its own arms: a push on something that won't move only fails, `blocked`, in the air too.

## Power

A move costs what a [robotic piston](/devices/robotic-piston/)'s does: each block it moves is paid for, and a push that
fails pays in full for the blocks it pushed on. On its thrusters a robot has nothing to push against but their thrust,
so each move costs more ([`power.cost.robotic_piston.flying`](/settings/#power-cost)).

## In mcos

It's `actuator0`, or the next free number, as a robotic piston is. With the
[devices library](/mcos/devices-library/), in a robot:

```lua
local devices = require("devices")
local piston = assert(devices.open("actuator0"))
local done = piston.wait(piston.push("front"))  -- waits for the robot's moves, then for its arm
print(done.ok, done.why or "")
```

From the shell, a method's file in [`/sys`](/mcos/dev/#calling-a-method-from-the-shell) takes the face:

```sh
echo up > /sys/class/actuator/actuator0/methods/push
```

Its methods are `/dev/actuator0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints how each move went, any program's, until Ctrl+C:

```
$ evtest actuator0
Device: actuator0, type actuator, id:5b0c77d2-...
Queues: actions (lossless)
Testing ... (interrupt to exit)
2 actions event=push action=1 ok=true
4 actions event=push action=3 call.args.1=up call.progress=0 face=up name=minecraft:bedrock ok=false why=blocked
```

## Example

A robot that pushes the block in front of it down a lane, following it a block at a time, until it won't go further:

```lua
{% include piston-card-lane.lua %}
```
