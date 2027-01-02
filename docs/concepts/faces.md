---
title: Faces
section: Concepts
order: 20
---

Some devices work on a side of a block: a [redstone card](/devices/redstone-card/) reads and
sets the signal on a face, a [robotic piston](/devices/robotic-piston/) pushes on one. Every
such device names a side the same way, and answers with the same names.

## The names

A face is a string: `front`, `back`, `left`, `right`, `up` or `down`.

Left and right are the block's own, as if it stood facing out of its front: standing in front of it,
facing it, its left is on your right. A robot names its sides the same way, so a case and a robot
facing the same way agree (as OpenComputers' sides do).

A program works the same however the block is turned. No device knows `north`, `south`, `east` or
`west`: a name that isn't a face fails with `{why = "bad_argument", value = "north", expected = "face"}`.

## Whose faces they are

The faces belong to what holds the device, never to a card: `front` on a redstone card is the front of
the case, the [hub](/hardware/expansion-hub/) or the [robot](/hardware/bot-golem/) it's in. The same card moved
to a robot works at the robot's faces, wherever it walks and whichever way it turns.

Every block with faces to name has a front with its own look, facing the player who placed it: a
case's front, a hub's card bays, a [robotic piston](/hardware/robotic-piston/)'s status panel. A robot's front
is the way it faces.

## Example

A redstone card in a case:

```lua
local devices = require("devices")
local card = assert(devices.open("redstone0"))
card.wait(card.set({front = {powered = 15}}))
print(card.get().front.powered)   -- 15
```

`set` puts a signal of 15 out of the case's front.

## The world's directions

A robot has a heading and a position of its own, and turns to a heading with
[`turnTo`](/devices/robotics/#turntoheading--action). Which way that is in the world is what it's been told: see
[its position](/devices/robotics/#where-it-is-its-position). A [GPS card](/devices/gps-card/) says where its computer
is in the world, and the heading it faces.
