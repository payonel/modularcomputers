---
title: Robotic Piston
section: Hardware
order: 140
---

A robotic piston is a piston a computer can push with.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Kind | Block |
| Kinds | Robotic Piston, Robotic Sticky Piston |
| Stack | 64 |
| Slots | 1, for a Bluetooth card |
| Power | Each push costs power, from the bus (a server setting: see [Settings](/settings/#power-cost)) |
| Faces | Its front, the one with a status panel, faces the player who placed it; its cable port is on the side it was placed against |

</div>

![The Robotic Piston window: one Bluetooth card slot](/assets/img/robotic-piston-window.png)
*The Robotic Piston's window: its one slot, for a Bluetooth card.*

## Use

Place a robotic piston and join it to a computer: a [cable](/hardware/cable/) goes on its one cable
port, the face it was placed against. It can push on every other face, when a program says so, naming them from its front (the one with a
status panel, which faces you as you place it). See
[Robotic Piston](/devices/robotic-piston/). A robot pushes with a [piston card](/devices/piston-card/).

It moves blocks as a piston does: the blocks in front move (the game's own piston rules, so it
cannot push obsidian or too many blocks), its arm comes out, and goes back after a moment. A push
costs power whether or not it moves anything. A program can also hold an arm out until it retracts it.

The sticky one pulls back what is in front of its arm when the arm goes back.

Instead of a cable, a [Bluetooth card](/devices/bluetooth-card/) in its slot links it to its computer
(right-click the piston to open the slot).

## Crafting

- **Robotic Piston:** a chip in the middle, pistons above, left and right of it, a copper ingot below
  it, and iron ingots in the four corners.
- **Robotic Sticky Piston:** a slime ball above a robotic piston.

## Notes

- An arm that's out is a block of its own, and cannot be pushed. Breaking it breaks the piston, as with the game's own:
  the piston drops, with the Bluetooth card in it, its other arms go, and it leaves its computer's bus.
