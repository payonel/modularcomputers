---
title: Power
section: Concepts
order: 30
---

A computer runs on stored power. Nothing in the mod ticks once a second per device to count it, so
a big build costs the server almost nothing: power is settled lazily, when someone looks.

## Units

Power is counted in whole units, and one unit a tick is shown as one watt. What is stored is shown
in watt-hours. Every draw, load and charge you see in a screen or tooltip goes through the same two
conversions, so the unit's name is one change in the mod. (The names may change; the
numbers will stay as they are.)

The yardstick is a running computer: a tier 1 CPU running plus one terminal, at their default
draws, 110 W. It's fixed, whatever the draws are set to. [Batteries](/hardware/battery/) are rated
in days of it, so a battery holds a fixed amount and a hungrier computer runs it down sooner.
Costs are counted in ticks of its CPU, 100 W for a tick.

## What draws power

A [CPU](/hardware/cpu/) draws while it runs, and much less while it waits for an
[interrupt](/concepts/interrupts/); off, nothing. Every device draws while it has power (a
[terminal](/devices/terminal/), a card, a disk), and its work costs more on top (a write to a
terminal, a robot's step). What each draws and what each action costs are server settings: see
[Settings](/settings/#power-draw) and [Settings](/settings/#power-cost). A change reaches what's
already built.

By default a higher CPU tier draws more while it runs and less while it waits, as real chips with
deeper idle states do. A computer that is mostly waiting for a key, as mcos is at its prompt, costs the waiting
rate, not the running one.

## What stores it

[Batteries](/hardware/battery/) sit in the case's battery bays. How many Minecraft days a full one
runs a computer is a server setting for each tier (see [Settings](/settings/#power-battery)); a
tier 2 also recharges itself while the computer isn't running anything.

## Bus-powered devices

Cards and cabled devices are powered like a USB device is: a device has power while a running
computer has it on its [bus](/concepts/bus/), and goes dark when that computer lets go. What it used
is a debt, settled lazily: every 20 ticks, or at an event such as a power-on or a hot-plug, and that
computer pays it. A device is on [one computer's bus at a time](/concepts/bus/#one-bus-at-a-time),
so one computer always pays for it.

Work costs power too. A [Disk Station](/devices/disk-station/)'s format, clone or install is paid
from the bus's power while a running computer supplies it, and from its battery
otherwise.

## What a program sees

`board.power()` gives the computer's power now: `{store, batteries, load}`, the case's own store, each battery by its bay, and
what the computer draws. In mcos it's files, [`/sys/class/power_supply`](/mcos/dev/#the-computer-itself).

A program can wait for a battery's charge to change too. The charge is counted in **marks** from empty up: 0%, 1%, 2%... Each one a
battery reaches, running down or charging, is an event. How far apart the marks are is the computer's **sensitivity**, in percent,
1 unless a program sets another: with 10 the events are at 0%, 10%, 20%..., with 0.3 at 0%, 0.3%, 0.6%, 0.9%, 1.2%...

- Empty is always a mark, whatever the sensitivity.
- A mark is said once: a charge that hovers at 49% is one event, until another mark is reached.
- A charge that goes over several marks at once says the last of them.
- A battery put in a bay says the mark it's at. One that never runs out says nothing.

The sensitivity is the computer's, for all its batteries. It stays when the computer is turned off, and goes when the computer is
picked up. A computer runs from its case's own store, which its batteries fill, so a program hears that its last battery is empty while the
store still runs it.

In mcos, [watch](/mcos/sys-api/#sysinotify--fd-syswatchfd-path) a battery's directory. This lights a lamp on a
[redstone card](/devices/redstone-card/)'s front while the battery is at 20% or less:

```lua
{% include battery-lamp.lua %}
```

The sensitivity is a file: `echo 5 > /sys/class/power_supply/case/sensitivity`.

On the [board](/concepts/device-layers/) the power is an id, `"power"`, with a [queue](/concepts/queues/) of its own, `events`:

```lua
board.setPowerSensitivity(5)
board.waitForInterrupt(nil, "power")
local ok, item = board.read("power", "events")
-- {seq = 1, event = "battery", bay = 0, percent = 45, stored = 11880000, capacity = 26400000}
```

`percent` is the mark, and `stored` and `capacity` are in power units, 72000 to a watt-hour.

## What you see

The case's view has meters for the load and the stored power.
A broken case is a power cut. An unloaded chunk only freezes a computer: see
[Persistence](/concepts/persistence/).
