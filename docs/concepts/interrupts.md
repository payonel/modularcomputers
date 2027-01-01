---
title: Interrupts
section: Concepts
order: 40
---

A computer that is waiting for a key does not ask "has a key been pressed?" a thousand times a
second. It sleeps, and the device wakes it. That is an interrupt.

## Level-triggered

What a device gives a program waits in its [queues](/concepts/queues/): keys typed, sightings, the
results of what the program asked for. An interrupt is **level-triggered**, as on real hardware: it's on
while a queue has something the program hasn't read, and off once it has read it all. It only says
"look now".

When one goes on while a computer is waiting for it, the computer is woken at once, as a real interrupt
pulls a CPU out of its halt instruction, instead of at its next tick.

## What has an interrupt

Every device with [queues](/concepts/queues/), one for each: a [terminal](/devices/terminal/) (a key), a
[network card](/devices/network-card/) (a frame), the sensors ([motion](/devices/motion-sensor/),
[audio](/devices/audio-sensor/), [weather](/devices/weather-sensor/)), a
[redstone card](/devices/redstone-card/) (a face changed, or a set was applied), a
[robot](/devices/robotics/) (a walk done), a [disk](/devices/disk/) (a file changed), an
[internet request](/devices/internet-card/) (part of a response) or connection (bytes came), a
[sound card](/devices/sound-card/) (its buffer has played down to half, or run out) and so on. The bus
itself has one, for the devices that join and leave.

A device reports every change to its state, from wherever it came, in its own terms. For a redstone
card, an event says the face and its level when the world or another card changed it; the card's own
changes are its `set`'s result, which says every face.

## How a program sees them

A program waits for some ids (devices, or `"bus"`), with a time limit or none, and is answered with the
queues that have something in them: `board.waitForInterrupt`, on [Queues](/concepts/queues/#waiting-for-one).
In [mcos](/mcos/) you rarely do that yourself: the kernel waits when no process can run, and wakes the
process that was blocked reading the device. A program just reads a device's file and the read returns
when there is something (see [/dev](/mcos/dev/)), or polls many files at once with `sys.poll` (see
[The sys library](/mcos/sys-api/)).

The firmware also moves what a device has into the program's memory ahead of its reads, a little like
DMA, as long as there is room. This means a key needs no call to arrive, so the latency of a key is one
round trip. When a device has more than fits, it keeps the rest in its queue.

## Device calls never wait

At the board, calling a device's method never waits for the device, and neither does reading its
queues: `board.read(terminal, "data")` with no keys typed gives `nil`. A method that starts something
slow (a robot walking, a craft, a download) answers as soon as it has started, and the device says how
it went later, with a result in its `actions` queue. Waiting is one call only: `board.waitForInterrupt`.

So a program that wants the next key waits for the device's interrupt, then reads, as real hardware
is used: reading a serial port's data register gives what's there, and the CPU sleeps on the port's
interrupt until there's more. Reading in a loop without waiting would spin, calling the device
thousands of times for nothing, at the CPU's running power.

In [mcos](/mcos/) the calls made for convenience do wait: `io.read()` returns when there's a line, and the
[devices library](/mcos/devices-library/)'s `robot.read("actions")` when there's a result. It's the same
wait and read done for you: your program sleeps until the device's interrupt, and gets what the device had.
A device file's ioctls are the device's methods as they are, so they never wait, as at the board:
`sys.poll` is their `board.waitForInterrupt`.

## One action at a time

A device that acts over time runs one **action** at a time, as a real robot's controller runs one
motion or a printer one job: a [robot](/devices/robotics/), a [crafting card](/devices/crafting-card/), an
[energy field card](/devices/energy-field-card/), a [redstone card](/devices/redstone-card/), a
[robotic piston](/devices/robotic-piston/). An action answers its number as it starts, and ends in a
result named after its method, in the device's lossless `actions` queue: `{event = "walk", action = 42,
ok = true}`, or `ok = false` and why.

- **At the board**, an action given while another runs is refused at once, `false, {why = "busy", id,
  queue}`, doing nothing: the call still never waits. The refusal names what to wait for: the queue
  whose next item ends the wait, and whose it is, the device's own or another's (a crafting card waiting
  for its robot's walk names the robot). Wait for it (`board.waitForInterrupt(nil, {id, queue})`), read
  it, then give the action again. A robot held in a field refuses with `held`, the same shape. Every such
  device has `sync`, which never waits either: `true` when no action of its own is under way, else
  `false`.
- **Through a device file's ioctls** it's the same: `nil, "busy", "EBUSY"` and the refusal, at once, and
  `sync` answers `true` or `false`. `sys.poll`'s `OUT` waits until the device can take an action.
- **With the [devices library](/mcos/devices-library/#one-action-at-a-time)** that wait is done for you: an
  action given to a busy device blocks the thread that gave it, and only that thread, until the device can
  take it, then starts it and returns; so does a line written to the device's file. So a series of actions
  runs in order, and more work at once means more [threads](/mcos/threads/). `devices.sync` waits until the
  device is idle, saying nothing of how the actions went: their results do.

Each device's page says which of its methods are free of this (a robot's `get` and `stop`; a field card's
`stop`); the others take their turn, readings too (a robot's `position`, a redstone card's `get`), so
they see the action before them done.

A failure ends its own action only: the next one runs as any would. There's no queue of actions to
drain and no fault to clear.

### No result is ever lost

A result is the one answer to how an action went, so a device never drops one, the way a disk
controller never drops a completion. With its `actions` queue full it refuses the next action instead
(`limit`), until some are read. What the world does is kept apart, in `events`, which is lossy: a storm
of it never costs a result. [Queues](/concepts/queues/) explains both, and what they mean for programs
sharing a device in mcos: **a program that gives actions reads their results, or opens the device's file
only to write**.

## Why it matters

A waiting computer draws the CPU's waiting rate, much less than its running rate: see
[Power](/concepts/power/).
