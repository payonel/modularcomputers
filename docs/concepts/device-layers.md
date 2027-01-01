---
title: Three ways to reach a device
nav: Device layers
section: Concepts
order: 45
---

A program can reach a device in three ways, each built on the one below it, as on a real computer:
a driver talks to the hardware, the kernel gives programs files, and a library makes the files
easy. Which you use depends on where your code runs and how much you want done for you.

```
  Layer 3   the devices library    robot.walk(3)   robot.read("actions")
              │  (a program's help, in user space)
  Layer 2   mcos's sys             sys.open("/dev/robotics0")   sys.poll   sys.ioctl
              │  (the kernel's files: it owns the devices)
  Layer 1   the board              board.list   board.invoke   board.waitForInterrupt   board.read
              │  (no OS: the motherboard itself)
            the device             its methods, its queues, their interrupts
```


| | Layer 1: the board | Layer 2: `sys` | Layer 3: `devices` |
|---|---|---|---|
| Where it runs | Code with no OS under it: the EEPROM, [your own OS](/os/), mcos's kernel | Any mcos program | Any mcos program |
| A device is | An address (`exp:0`, `id:...`) | A file (`/dev/redstone0`) | A table of its methods |
| Calling a method | `board.invoke(address, "set", ...)` | `sys.ioctl(fd, "set", ...)` | `card.set(...)` |
| Reading a [queue](/concepts/queues/) | `board.read(address, "events")`: `nil` when it's empty | `sys.ioctl(fd, "read", "events")`: `nil` when it's empty | `card.read("events")`: waits for an item |
| An action while another runs | `false, {why = "busy", ...}` | `nil, "busy", "EBUSY", {...}` | waits its turn |
| Waiting, up to a time | `board.waitForInterrupt(seconds, address)` | `sys.poll({[fd] = {PRI = true}}, seconds)` | `devices.event(card, seconds)` (it reads the item too) |
| Which queues it has | `board.queues(address)` | `/sys/class/redstone/redstone0/queues` | the same |
| Finding a device | `board.list()` | `/dev`, `/sys/class` | `devices.list`, `devices.wait` |
| Who owns it | You: nothing else runs | The kernel, for all programs | The kernel (the library is only a program's help) |

The tutorial [One device, three ways](/tutorials/device-layers/) does the same job at each layer,
every program complete.

## Where waiting is done

**The board's calls and a file's ioctls never wait; what's built on them for convenience does.** The
`devices` library, `io`, [`http`](/mcos/sys-api/#http), and `sys`'s own `read`, `write` and `connect` put the
calling thread to sleep until there's something to give it. To go on while nothing's there, use the ioctl;
to wait on your own terms (several things at once, a time limit), put the ioctl in a loop round
`sys.poll`.

## Three rules, at every layer

- **A device's methods never wait.** A call answers at once with what the device has
  now: a robot's `walk` answers its number as it starts, and a device running
  [one action](/concepts/interrupts/#one-action-at-a-time) answers the next `false, {why = "busy", id,
  queue}` (what to wait for). Every failure is such a table at the board, its why and its own fields,
  always the same for that why. Layer 3 waits for the device's turn, its thread only, and calls again. See
  [Interrupts](/concepts/interrupts/#device-calls-never-wait).
- **What a device gives waits in its [queues](/concepts/queues/)**, and an interrupt says it's there.
  A lossless queue (a robot's results) refuses more when it's full; a lossy one (what a sensor saw)
  drops its oldest and says so. A queue is ready while something in it is unread, so a program never
  misses anything by being busy: it waits, then reads it all.
- **The items are the device's own tables**, the same at every layer: `{seq = 44, event = "walk", action
  = 42, ok = true}`, `{seq = 51, event = "change", face = "west", level = 15, powered = 0}`. Each
  device's page lists its queues and what's in them.

## Layer 1: the board

The board's API is the motherboard itself: a global table, `board`, that code with no operating
system under it calls. The [EEPROM](/devices/eeprom/)'s bootloader uses it, mcos's kernel uses it, and
[your own OS](/os/) does. Its calls are listed in [Devices](/devices/#from-the-eeprom-the-board-api).

At this layer your code is the only code: it finds a device in `board.list()`, sleeps with
`board.waitForInterrupt` until one of its queues has something, reads it with `board.read`, and calls its
methods with `board.invoke`, which answers `true` and the method's results, or `false` and its failure
(`{why, ...}`). Nothing is shared, nothing is buffered, nothing is in the way:
it's as close to the hardware as a program gets, and it's what every layer above is made of.

```lua
board.waitForInterrupt(nil, {card, "events"})    -- sleep until a face changes
local ok, change = board.read(card, "events")   -- take it (nil: nothing left)
```

## Layer 2: mcos's `sys`

Under [mcos](/mcos/) a program never calls the board: the kernel owns every device, and gives each a
file in [/dev](/mcos/dev/), as Linux does. Many programs can share a device this way, and the kernel
decides who waits for what. A program uses a device's file as any file:

- **`sys.open("/dev/robotics0")`** gives a file descriptor.
- **Its ioctls are the device's methods**, by name: `sys.ioctl(fd, "walk", 3)`, answering as the method
  does, at once (nil, its why, its errno and the failure's table when it fails). An action given to a busy
  device fails with `EBUSY`.
- **`sys.ioctl(fd, "read", "actions")`** gives the next item of a queue, or `nil` when there's none yet;
  with no queue named, of any. `sys.ioctl(fd, "listen", "events")` says which the file is given: a file open to read is given
  them all, and [must read what it's given](/concepts/queues/#read-what-your-file-listens-to-or-hold-others-up).
- **`sys.poll({[fd] = {PRI = true}}, seconds)`** is the wait: it sleeps until the file has something to
  read, with a time limit, or beside other files. `{PRI = true, queues = {"actions"}}` is for the queues
  named alone, and `OUT = true` until the device can take an action.
- **Its text is the device too**, for the shell: `cat /dev/redstone0` reads a line a face, and
  `echo "set east 15" > /dev/redstone0` sets one. A line written is a method's call, by the
  method's own name, then its arguments, as its ioctl is (`set east 15` is
  `set({east = {powered = 15}})`); a line that isn't one fails with `EINVAL`. Each device's page
  says what its file reads and takes.

```lua
local fd = sys.open("/dev/redstone0")
sys.ioctl(fd, "listen", "events")
sys.poll({[fd] = {PRI = true}})             -- sleep until a face changes
local change = sys.ioctl(fd, "read")        -- take it (nil: nothing there)
```

See [The sys library](/mcos/sys-api/) for every call.

## Layer 3: the `devices` library

The [devices library](/mcos/devices-library/) is a program's help with layer 2, in user space, as
libudev is on Linux: it makes nothing new possible, only shorter to write and easier to learn.

- **`devices.open("robotics0")`** gives the device as a table of its methods: `robot.walk(3)` is the
  file's ioctl, waiting for the robot's turn, and `robot.read("actions")` its `read`, waiting for an item;
  `pairs(robot)` lists them, and `tostring(robot.walk)` is what the method does.
- **`devices.event(robot[, seconds])`** is its next item, waited for up to a time.
  **`devices.sync(robot)`** waits until the robot is idle; how each action went is its result, in `actions`.
- **`devices.wait("charger")`** waits for a device to come onto the bus (inotify on `/dev`), and
  **`devices.list`** and **`devices.info`** say what's there.

```lua
local card = devices.open("redstone0")
card.listen("events")
local change = card.read()                  -- the next change, waited for
card.set({east = {powered = 15}})
```

## Which to use

- **Writing an OS, or code for the EEPROM:** layer 1 is all there is.
- **A program under mcos:** layer 3 for most things; layer 2 when nothing may wait, when you want to wait
  on several things at once (a device and a socket and the keyboard in one `sys.poll`), or to see exactly
  what happens.
- **At the shell:** a device's file (`cat`, `echo`), layer 2's text.
