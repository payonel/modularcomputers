---
title: Cable
section: Hardware
order: 100
---

A cable joins a computer to the devices outside it.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Kind | Block |
| Stack | 64 |
| Recipe | Makes 8 |

</div>

## Use

Place cables between a computer and the screens, hubs and other devices you want on its
[bus](/concepts/bus/). A cable reaches out to every neighbor that takes one on that side: other
cables and hubs on any side; screens, computers and the other cabled blocks on any side but their
front; a [robotic piston](/hardware/robotic-piston/) only on its one port. Its
model shows each connection it makes.

A block right against a computer, not against its front, is on its bus without a cable.
[Screens](/hardware/screen/) and [expansion hubs](/hardware/expansion-hub/) pass the connection on;
other devices end it. A [case](/hardware/case/) ends it too: a cable can join two computers, but
a computer is not a switch.

A device is on one computer's bus at a time. The first computer to have it holds it.

A computer follows its cables out to at most 4096 blocks (cables, screens, hubs and devices),
nearest first. Anything farther along isn't on its bus, and the server's log says the cables reach
past the limit.

You can also join devices without a cable using a [Bluetooth card](/devices/bluetooth-card/).

## Crafting

A copper ingot in the middle with dried kelp in the eight places around it makes 8 cables.

## Notes

- External devices are hot-plugged: one that is not connected is not on the bus.
