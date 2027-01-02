---
title: Charging pad
section: Devices
order: 160
---

A [charging pad](/hardware/charging-pad/) on the bus says what it's doing, and when a robot comes
onto it and leaves.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `charger` |
| Where | Cabled, right against a computer, or by a [Bluetooth card](/devices/bluetooth-card/) in it |
| `/dev` | `charger0` |
| Power | What it gives a robot, while a running computer supplies it |

</div>

## In mcos

With the [devices library](/mcos/devices-library/):

```lua
local devices = require("devices")
local pad = assert(devices.open("charger0"))
local now = pad.get()
print(now.charging, now.docked, now.buffer .. " of " .. now.capacity)
local event = pad.event()  -- waits until something comes onto it, or leaves
print(event.event, event.id)
```

From the shell, [`/sys`](/mcos/dev/#sys-the-devices-as-text) has its `state` (`charging` or `idle`), `docked` (the board on it, `-` for
none), `buffer` and `capacity`:

```sh
cat /sys/class/charger/charger0/state
```

Its methods are `/dev/charger0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints each robot that comes to the pad and each that leaves, by its board's id, until Ctrl+C:

```
$ evtest charger0
Device: charger0, type charger, id:2b7e5f10-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=docked id=4f0c2a9e-41d7-4c4e-9b0a-2f3c4d5e6f70
2 events event=undocked id=4f0c2a9e-41d7-4c4e-9b0a-2f3c4d5e6f70
```

How full the pad is isn't an event: `/sys/class/charger/charger0/buffer` says it.

## Methods

### get() → {charging, docked, buffer, capacity}

Whether it's charging now, `docked`, the board id of what's on it (whatever it is: `""` for
nothing), and its buffer's level and capacity, in power units.

## Events

In its one [queue](/concepts/queues/), `events`, which is lossy:

| `event` | Other fields | When |
|---|---|---|
| `docked` | `id` (its board's id) | something stood on it |
| `undocked` | `id` | it left |

When it's full the oldest goes, and the next one read says how many did, `lost`. With no program
running on the board that has it, it takes no data: its events go.

## Example

Log every robot that comes to the pad and leaves it:

```lua
{% include charger-log.lua %}
```
