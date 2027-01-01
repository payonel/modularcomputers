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

`/dev/charger0` is read only: a line saying what it's doing, the robot on it (its board's id, or
`-`), and its buffer:

```
charging 4f0c2a9e-... 1200/26400
idle - 26400/26400
```

The state is taken at the first read after opening or seeking to the start. Opening it to write
fails with `EACCES`. A robot docking or undocking makes the file ready for `sys.poll`'s
`PRI`. The file's ioctls are the device's methods, by name, in any open mode, and `read`, its next event
(`nil`: none yet); with the [devices library](/mcos/devices-library/), `devices.open("charger0").read()` waits
for one.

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

How full the pad is isn't an event: `cat /dev/charger0` says it.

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
