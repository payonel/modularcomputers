---
title: Queues
section: Concepts
order: 42
---

Everything a device gives a program waits in a **queue** of that device until it's read: a robot's
finished walk, a creature a sensor saw, a key typed, a network frame. A device has a queue for each
sort of thing, by name, and one call reads any of them. This page explains them at the board, then
what [mcos](/mcos/) makes of them.

## Lossless and lossy

Every queue is one or the other, and that's the only thing about it a program must know:

- **A lossless queue never throws anything away.** When it's full, whoever would add to it is refused:
  a robot with its results unread refuses the next walk, a network card with its frames unread refuses
  the sender. What you asked for is never lost.
- **A lossy queue drops its oldest when it's too full**, and the item read after the gap says how many
  went, with `lost`. All that comes within a tick stays in the device till your program has had its turn;
  then the oldest go, down to the queue's `capacity`. What the world does (a creature walking by, a lever flipped, a shove) goes in one
  of these, as no program controls how much of it comes.

A device never mixes the two in one queue, so a storm of sightings can't cost you the result of your
own walk.

| Queue | Lossless | Holds | Found on |
|---|---|---|---|
| `actions` | yes | the **results** of the actions you gave it | [robotics](/devices/robotics/), [redstone](/devices/redstone-card/), [energy field](/devices/energy-field-card/) and [crafting](/devices/crafting-card/) cards, [robotic piston](/devices/robotic-piston/), [disks](/devices/disk/) (`setMode`) and their open files (`close`), [Disk Station](/devices/disk-station/); an [internet card](/devices/internet-card/)'s requests and connections (`request`, `connect`, `close`) |
| `events` | no | what happened: a sighting, a change, a notice; or a log | the sensors, robotics, the redstone and energy field cards, the [charging pad](/devices/charger/), [disks](/devices/disk/); the [operator](/devices/operator-card/), [internet](/devices/internet-card/) and [network](/devices/network-card/) cards (their logs); the [sound card](/devices/sound-card/) and an internet [connection](/devices/internet-card/#a-connection) (how full its buffer is: only the last event is kept); the bus |
| `data` | no | the bytes typed at a [terminal](/devices/terminal/) | terminals, `"console"` |
| `data` | yes | the frames that came | network cards |
| `data` | yes | the bytes that came: a response's body, or a connection's | an [internet card](/devices/internet-card/)'s requests and connections |

Go by a queue's `lossless`, not its name: a device tells you which it is.

## Which queues a device has

`board.queues(id)` gives them by name, or `nil` for a device that isn't there:

```lua
for name, queue in pairs(board.queues(robot)) do
  print(name, queue.lossless, queue.capacity, queue.used, queue.prefetched, queue.doc)
end
```

- `lossless`: `true` or `false`.
- `capacity`: the most it holds, in items (in bytes, for a queue of bytes). It's a
  [server setting](/settings/#device), so read it, never assume it.
- `used`: how much waits in the device now. Close to `capacity`, a lossless queue is about to refuse,
  and a lossy one to drop. In a burst a lossy one's is more than its `capacity`, till the tick ends.
- `prefetched`: how much is in the computer's memory already, taken from the device ahead of your
  reads. Nothing can drop it there.
- `doc`: what it's for, in a sentence.

A device with nothing to give (an EEPROM) has none.

## Reading one

`board.read(id, queue[, n])` takes the next item. It never waits:

| Answer | Means |
|---|---|
| `true, item` | the oldest item, taken |
| `true, nil` | nothing's there now |
| `false, {why, ...}` | it failed: the device is gone, or has no such queue (`not_found`) |

A queue of bytes gives a string: all that's there, or at most `n` bytes.

## Waiting for one

`board.waitForInterrupt(seconds, ...)` sleeps until something can be read. Each argument after
`seconds` (`nil`: no limit) is an id, for any of its queues, or a table of an id and the queues you
want:

```lua
local woke = board.waitForInterrupt(nil, robot)               -- any of the robot's queues
local woke = board.waitForInterrupt(5, {robot, "actions"}, sensor) -- its results, or anything of the sensor's
```

It answers with a table by id, each entry the queues with something in them:

```lua
for id, queues in pairs(woke) do
  for _, queue in ipairs(queues) do
    print(id, queue, board.read(id, queue))
  end
end
```

- The time ran out: `{}`.
- A device that isn't there, or that leaves while you wait: its entry has `missing = true`, at once.
  To wait for a device to come, wait on `"bus"`, whose `events` say each device that `joined` or
  `left`.
- With no ids it's a sleep: `board.waitForInterrupt(0.5)`.
- A queue is ready for as long as something in it is unread, so nothing is missed between a read and
  the next wait. Leave a queue unread and a wait on it returns at once, every time: name only the
  queues you'll read.

## Which result is mine

Each device counts, from 1 at every boot, everything that happens on it. An **action** (a method that
starts something and ends later: `walk`, `set`, `craft`) answers its number, and every item has its
own, `seq`. A result also has `action`, the number of the action it's for:

```lua
local _, action = board.invoke(robot, "walk", 3)     -- 42
-- in events:   {seq = 43, event = "notice", why = "shove", drift = {forward = 0, right = 1, up = 0, heading = 0}}
-- in actions:  {seq = 44, event = "walk", action = 42, ok = true}
```

So waiting for your own walk is reading results until one's `action` is at least yours:

```lua
local done
repeat
  board.waitForInterrupt(nil, {robot, "actions"})
  _, done = board.read(robot, "actions")
until done and done.action >= action
```

Numbers only grow, with gaps, and across a device's queues they say what came first. A world saved and
loaded goes on counting; a reboot starts again.

## When a lossless queue is full

The device refuses what would add to it, doing nothing: `false, {why = "limit", of = "actions", max =
capacity}`, `of` the queue and `max` its capacity. Read some results, and give the action again. Calls
that have no result (`position`, `get`, `stop`) are never refused for it. A program that gives actions
and never reads their results fills its device, and that is the program's to fix: read them.

## When a device goes, or its computer does

A device taken off the bus loses what its queues held, as a network card pulled out of a real computer
does. So does every device of a computer that stops: the next program starts with empty queues.

A computer whose chunk unloads hasn't stopped, only [frozen](/concepts/persistence/), and its queues are
kept for it. If a cabled device is in a chunk still loaded, what the program asked of it goes on, and the
result waits in its queue until the computer is back, unless another computer takes the device meanwhile:
then it [starts over](/concepts/bus/#one-bus-at-a-time), its queues empty. What the world does meanwhile isn't kept: keys,
frames and sightings are taken only while a program runs.

## In mcos

Under [mcos](/mcos/) many programs can use one device, so the kernel reads its queues and gives **every
file open for reading everything**: a script and a `cat` each see all of it. Each file has a small
buffer for each queue (32 items), and what happens when one is full depends, again, only on whether the
queue is lossless:

| | A file's buffer is full | No file is open to read it |
|---|---|---|
| Lossless | the kernel takes no more of that queue till the file is read or closed | each item is taken and dropped |
| Lossy | that file's oldest goes, counted in `lost` | it stays in the device, which drops its own oldest when full |

A file gets what comes after it was opened, never what waited before, as on Linux.

A file stays open when its device leaves the bus: its calls and reads fail, and a poll says `HUP`. Put the
device back and the same file goes on, giving first what it had for you before the device left. The device's
numbers begin again from 1, so don't compare a `seq` or an `action` with one from before.

### Reading through a file

The [devices library](/mcos/devices-library/) reads a queue and waits for what's to come:

```lua
local robot = assert(devices.open("robotics0"))
local action = assert(robot.walk(3))      -- its number
local done = robot.read("actions")        -- the next result, waiting for it
local item = robot.read()                 -- the next item of any queue, in the order they came
local soon = devices.event(robot, 5)      -- the same, for at most 5 seconds
```

Under it are two ioctls that every such file has, beside the device's own methods, `read([queue[, n]])` and
`listen([queue, ...])`. **An ioctl never waits**, as the board's calls don't: `read` gives `nil` when
there's nothing yet, and `sys.poll` is the wait. A device's file has `PRI` while there's something for it
to read: of any queue it listens to, or, asked for by a queue's name, of that one. A queue of bytes has
to be named.

```lua
local fd = assert(sys.open("/dev/robotics0"))
local action = assert(sys.ioctl(fd, "walk", 3))
local done = sys.ioctl(fd, "read", "actions")
while not done do                               -- nil: nothing yet
  sys.poll({[fd] = {PRI = "actions"}})          -- sleeps until there's a result
  done = sys.ioctl(fd, "read", "actions")
end
```

### Read what your file listens to, or hold others up

Nothing in a lossless queue may be dropped, so **one file that never reads its results holds up
everyone's**: its buffer fills, then the device's queue, and then the device takes no more actions,
whoever gives them, until that file reads or closes. It's what `tee` does when one of its outputs
stops reading. This program stops by itself in the end:

```lua
-- WRONG: the file is open to read, so it's given each set's result, and never reads one
local card = assert(devices.open("redstone0"))
while true do
  card.set({north = {powered = 15}})
  sys.sleep(1)
  card.set({north = {powered = 0}})
  sys.sleep(1)
end
```

There are three ways to put it right, and which to use depends on what the program wants to know:

- **It wants to know how each went:** read the results, `card.read("actions")`, after each action.
- **It wants none of it:** write lines to a file open only to write (`echo`'s way, or
  `io.open("/dev/redstone0", "w")`). Such a file is given nothing and holds up nobody, and its ioctls
  work as ever.
- **It wants only what the world does:** say so with `listen`:

```lua
local card = assert(devices.open("redstone0"))
card.listen("events")                   -- from now on, only the lossy queue
while true do
  local change = card.read()            -- a face the world changed
  if change.face == "west" then
    card.set({east = {powered = change.level}})
  end
end
```

`listen([queue, ...])` says which queues a file is given and polled for, from now on; with none named,
all of them again. A program that polls a device's file and reads only its state (a redstone card's
lines) needs it too: a result it never reads keeps the file ready, so its poll would return at once,
for ever.

### What `lost` counts

`lost` is one number for all that went between an item and the one read before it: what the device
dropped because its queue was full, and what the kernel dropped because your file's buffer was. Your
program sees no difference: it read too slowly for how much came. If that's too often, the server's
operator can raise the device's depth ([Settings](/settings/#device)).

```lua
local event = sensor.read("events")
if event.lost then
  print(event.lost .. " sightings went by before this one")
end
```

Items nobody has asked for wait in the device, so a program that sleeps and then reads has the device's
whole queue to catch up from, not only 32. The 32 matter when several files read one device at
different speeds: the quick one's reads bring the items out, and the slow one keeps its newest 32.

### Seeing them from the shell

```
$ ls /sys/class/robotics/robotics0/queues
actions  events
$ cat /sys/class/robotics/robotics0/queues/events/used
3
```

Each queue is a directory with a file for its `lossless`, `capacity`, `used` and `doc`. A device whose
file reads as its queues (a sensor, a piston, a card's log) can just be watched: `cat /dev/motion0`
prints each item as it comes. [`evtest`](/programs/evtest/) does it for any device, every queue at once:

```
$ evtest robotics0
Device: robotics0, type robotics, id:4f0c2a9e-...
Queues: actions (lossless), events (lossy)
Testing ... (interrupt to exit)
2 actions event=walk action=1 ok=true
```

A [network card](/devices/network-card/)'s frames are the exception: the kernel's sockets read them, so
its file offers only its log.
