---
title: Three ways to reach a device
nav: Device layers
section: Concepts
order: 45
---

A program can reach a device in three ways, each built on the one below it, as on a real computer:
a driver talks to the hardware, the kernel gives programs files, and a library makes the files
easy. Which you use depends on where your code runs. Under [mcos](/mcos/), that's nearly always the
library.

```
  Layer 3   the devices library    robot.walk(3)   robot.wait(sid)   robot.event()
              │  (a program's help, in user space)
  Layer 2   mcos's sys             sys.open("/dev/robotics0")   sys.ioctl   sys.poll
              │  (the kernel's system calls: it owns the devices)
  Layer 1   the board              board.list   board.invoke   board.read   board.waitForInterrupt
              │  (no OS: the motherboard itself)
            the device             its methods, its queues, their interrupts
```

| | Layer 1: the board | Layer 2: `sys` | Layer 3: `devices` |
|---|---|---|---|
| Who uses it | The EEPROM, [your own OS](/os/), mcos's kernel | Programs close to the kernel: shells, servers, libraries | Nearly every program |
| A device is | An address (`exp:0`, `id:...`) | A file (`/dev/redstone0`) | A table of its methods |
| Calling a method | `board.invoke(address, "set", ...)` | `sys.ioctl(fd, "set", ...)` | `card.set(...)` |
| The next thing that happened | `board.read(address, "events")`, a [queue](/concepts/queues/) at a time | `sys.ioctl(fd, "next")` | `card.event()` |
| How an action went | read `"actions"` until its number | `sys.ioctl(fd, "next", "actions")` until its number | `card.wait(sid)` |
| ...with nothing there | `true, nil` | waits | waits |
| An action while another runs | `false, {why = "busy", ...}` | waits its turn | waits its turn |
| A time limit | `board.waitForInterrupt(seconds, address)` | `sys.poll({[fd] = {PRI = true}}, seconds)` | `card.event(seconds)`, `card.wait(sid, seconds)` |
| Not waiting | it never does | the file's `O_NONBLOCK` | |
| Which queues it has | `board.queues(address)` | `/sys/class/redstone/redstone0/queues` | the same |
| Finding a device | `board.list()` | `/dev`, `/sys/class` | `devices.list`, `devices.wait` |
| Who owns it | You: nothing else runs | The kernel, for all programs | The kernel (the library is only a program's help) |

The tutorial [One device, three ways](/tutorials/device-layers/) does the same job at each layer,
every program complete.

## Where waiting is done

- **A device and the board never wait.** A call answers at once with what the device has now. One that can't be done
  yet says so, and what to wait for.
- **The kernel waits for you.** A system call stops its program until it's done: a read with nothing there, a
  command to a busy robot. The other programs, and the program's other [threads](/mcos/threads/), go on. It's built from the
  board's calls that don't wait ([How system calls are built](/os/syscalls/)), and a program can turn it off for a
  file, as on Linux ([`O_NONBLOCK`](/mcos/dev/#a-file-that-doesnt-wait)).
- **Libraries wait because `sys` does.** `devices`, `io` and [`http`](/mcos/sys-api/#http) only make the calls pleasant.

## Two rules, at every layer

- **What a device gives waits in its [queues](/concepts/queues/)**, and an interrupt says it's there.
  A lossless queue (a robot's results) refuses more when it's full; a lossy one (what a sensor saw)
  drops its oldest and says so. A queue is ready while something in it is unread, so a program never
  misses anything by being busy.
- **The items and the failures are the device's own tables**, the same at every layer: `{seq = 44, event = "walk", action
  = 42, ok = true}`, `{why = "bad_argument", argument = 1, value = "x", expected = "integer"}`. Each
  device's page lists its methods, its queues and what's in them.

## Layer 1: the board

The board's API is the motherboard itself: a global table, `board`, that code with no operating
system under it calls. The [EEPROM](/devices/eeprom/)'s bootloader uses it, mcos's kernel uses it, and
[your own OS](/os/) does. Its calls are listed in [Devices](/devices/#from-the-eeprom-the-board-api).

At this layer your code is the only code: it finds a device in `board.list()`, sleeps with
`board.waitForInterrupt` until one of its queues has something, takes it with `board.read`, and calls its
methods with `board.invoke`, which answers `true` and the method's results, or `false` and its failure.
Nothing is shared, nothing is in the way: it's as close to the hardware as a program gets, and it's what every layer above
is made of.

```lua
board.waitForInterrupt(nil, {card, "events"})    -- sleep until a face changes
local ok, change = board.read(card, "events")    -- take it (nil: nothing left)
board.invoke(card, "set", {east = {powered = 15}})
```

## Layer 2: mcos's `sys`

Under mcos a program never calls the board: the kernel owns every device, and gives each a
file in [/dev](/mcos/dev/), as Linux does. Many programs can share a device this way.

```lua
local fd = assert(sys.open("/dev/redstone0"))
sys.ioctl(fd, "subscribe", "events")         -- only what the world does
local change = sys.ioctl(fd, "next")         -- the next change, waited for
sys.ioctl(fd, "set", {east = {powered = 15}})
```

A file's ioctls are its device's methods by name, and two of the kernel's, `next` and `subscribe`. `sys.read` and
`sys.write` are for the few devices that have bytes: a terminal, a raw disk, the sound card. See
[/dev and /sys](/mcos/dev/) for the files and [Programming with sys](/mcos/sys-guide/) for whole programs.

## Layer 3: the `devices` library

The [devices library](/mcos/devices-library/) is a program's help with layer 2, in user space, as
libudev is on Linux. It makes nothing new possible, only shorter to write and easier to learn:
`robot.walk(3)` is the file's ioctl, `pairs(robot)` lists what the robot can do, and
`tostring(robot.walk)` is what `walk` does.

```lua
local card = assert(devices.open("redstone0"))
local change = card.event()   -- the next thing that happens on it, waited for
card.set({east = {powered = 15}})
```

## Which to use

- **A program under mcos:** layer 3.
- **One that waits for several things at once** (a device, a socket and the keyboard), or that may not wait: layer 2,
  for that part. The two mix: `devices.info(robot).fd` is the robot's file.
- **Writing an OS, or code for the EEPROM:** layer 1 is all there is.
- **At the shell:** [`/sys`](/mcos/dev/#sys-the-devices-as-text) to see how a device is, set it and call its methods, and
  [`evtest`](/programs/evtest/) to watch what it says.
