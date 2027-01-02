---
title: Devices
section: Devices
order: 0
---

A device is anything on a computer's [bus](/concepts/bus/): a terminal, a disk, a card, a sensor, a
piston. This section is the programming reference for every one: what it is called, which methods
it has, what its queues hold, and how to use it in mcos. For how a device is built,
crafted or placed, see the [Hardware](/hardware/) section.

## What every device has

Every device has several names, as devices do on a real computer (see [Names](/concepts/names/)):

- **A slot path**, fixed by where it is plugged in: `eeprom`, `sata:0`, `exp:1`. A cabled device has none.
- **An id**, written `id:<uuid>`, which every device has however it is connected. The id stays the
  same if you move a part to another slot.
- **A kernel name** in mcos, such as `redstone0`, `storage1` or `dsp`. It is the device's type
  (its underscore dropped: `diskstation0`) followed by a number, counted from 0 in bus order; the
  EEPROM is just `eeprom`, and sound cards have Linux's names, `dsp` and then `dsp1`. Run `lsdev -i` to see every device's name, type, slot
  path and id.

Every device also has a **type**, which the bus reports as a lower case word:

| Type | Device |
|---|---|
| `terminal` | [Terminal](/devices/terminal/) |
| `storage` | [Hard disk](/devices/disk/) |
| `disk_station` | [Disk Station](/devices/disk-station/) |
| `eeprom` | [EEPROM](/devices/eeprom/) |
| `redstone` | [Redstone card](/devices/redstone-card/) |
| `network` | [Network card](/devices/network-card/) and [WLAN cards](/devices/wlan-card/) |
| `bluetooth` | [Bluetooth card](/devices/bluetooth-card/) |
| `sound` | [Sound card](/devices/sound-card/) |
| `internet` | [Internet card](/devices/internet-card/) |
| `operator` | [Operator card](/devices/operator-card/) |
| `motion` | [Motion sensor](/devices/motion-sensor/) |
| `hearing` | [Audio sensor](/devices/audio-sensor/) |
| `weather` | [Weather sensor](/devices/weather-sensor/) |
| `gps` | [GPS card](/devices/gps-card/) |
| `actuator` | [Robotic piston](/devices/robotic-piston/), [piston card](/devices/piston-card/) |
| `robotics` | [Robotics device](/devices/robotics/) |
| `charger` | [Charging pad](/devices/charger/) |
| `crafting` | [Crafting card](/devices/crafting-card/) |
| `field` | [Energy field card](/devices/energy-field-card/) |
| `fabricator` | [Photomask](/hardware/photomask/) (no methods) |

Besides its type, a device says a little about itself (`board.info`, below): its label, and what its
kind adds, such as a disk's tier and capacity. Each page lists these.

## How a program reaches a device

There are three layers, each built on the one below: the board (code with no OS under it), mcos's
files (`sys`), and the `devices` library over them. Which you use depends on where your code runs.
[Three ways to reach a device](/concepts/device-layers/) compares them, and the tutorial
[One device, three ways](/tutorials/device-layers/) does one job at each.

### In mcos: the devices library, /dev and /sys

Programs under [mcos](/mcos/) never call the board: the kernel owns every device. What nearly every program uses is the
[devices library](/mcos/devices-library/), which gives a device as a table of its methods. Its calls wait for what they need, so a program
reads from top to bottom:

```lua
local devices = require("devices")
local card = assert(devices.open("redstone0"))
card.wait(card.set({front = {powered = 15}}))  -- sets it, and waits until it's done
local item = card.event()                      -- waits for the next thing that happens on it
```

Under it, every device is a file in [`/dev`](/mcos/dev/), as on Linux: its methods are the file's ioctls, by name
(`sys.ioctl(fd, "set", {...})`), and the few devices that have bytes (a terminal, a raw disk, the EEPROM, a sound card) are read and
written as any file. From the shell, [`/sys`](/mcos/dev/#sys-the-devices-as-text) has each device's state as small text files, and
[`evtest`](/programs/evtest/) prints what a device gives as it comes:

```sh
lsdev -i
cat /sys/class/redstone/redstone0/front/level
echo 15 > /sys/class/redstone/redstone0/front/powered
evtest redstone0
```

Each device page has an *In mcos* section. A network card's data goes through sockets
([Networking](/mcos/networking/)), and terminals are merged into the console (`/dev/console`). For everything else mcos
offers (processes, sockets, polling), see [Programming with sys](/mcos/sys-guide/) and the [sys API](/mcos/sys-api/).

### From the EEPROM: the board API

Code that runs straight from the [EEPROM](/devices/eeprom/), with no operating system, and the mcos
kernel itself, can use a global `board`. It is the motherboard's API:

| Call | Gives |
|---|---|
| `board.list()` | the devices on the bus, in bus order: a table each with `address`, `id` and `type` |
| `board.info(address)` | a table about one device: `address`, `id`, `type`, `label` (`""` when it has none; `id` too, for a virtual device such as `console`) and what its kind adds; nil if there is no such device |
| `board.methods(address)` | the names of the device's methods, in name order |
| `board.doc(address, method)` | one line saying what a method does |
| `board.invoke(address, method, ...)` | calls a method: `true` and its results, or `false` and its failure, `{why, ...}` (a busy device's refusal: `{why = "busy", id, queue}`, the queue whose news ends the wait) |
| `board.queues(id)` | its [queues](/concepts/queues/) by name: `{lossless, capacity, used, prefetched, doc}` each; nil if there is no such device |
| `board.read(id, queue[, n])` | the next item of a queue, taken: `true, item`; `true, nil` when nothing's there; or `false` and its failure |
| `board.waitForInterrupt(seconds, ...)` | waits until one of the ids, or tables of an id and its queues, has something to read, or the time passes; gives a table by id of the queues that do ([Queues](/concepts/queues/#waiting-for-one)) |
| `board.setLabel(address, label)` | gives a device a label (see below) |

The **address** is any of the device's names: its slot path, its `id:<uuid>`, or `console`, a virtual
device that writes to and reads from every terminal.

**A call never waits**: a method answers at once with what the device has now, a read of a queue with
what's in it (`nil`: nothing), and a slow action answers when it has started, with its number, its result
coming later in the device's `actions` queue. To wait for a device, use `board.waitForInterrupt`, then
read. See [Queues](/concepts/queues/) and
[Interrupts](/concepts/interrupts/#device-calls-never-wait). A device that acts over time (a robot, a
crafting card, a field card, a redstone card, a robotic piston, a piston card) runs [one action at a
time](/concepts/interrupts/#one-action-at-a-time): given one while another runs, it answers
`false, {why = "busy", id, queue}`, the queue whose news ends the wait (its own, or another device's). A
device never drops a result: given an action with that queue full, it answers
`false, {why = "limit", of = "actions", max}` until its program reads some
([No result is ever lost](/concepts/interrupts/#no-result-is-ever-lost)).

A call never stops the machine. If a device is gone, or an argument is wrong, `board.invoke`
returns `false` and its failure: a table, its `why` a word and its fields, the same for every
failure with that why (`{why = "fault", condition = "missing", part = "legs", message = "legs required"}`):

| why | fields | means |
|---|---|---|
| `busy`, `held` | `id`, `queue` | wait: that device's queue has news when it's free (mcos waits for you) |
| `bad_argument` | `argument` (its position, from 1), `value` (as given), `expected` (a word: `string`, `integer`, `face`, `count`...) | it can't use an argument |
| `not_found` | `kind` (`device`, `method`, `entity`, `file`, `container`, `slot`, `block`, `queue`, `boot_entry`, `offset`...), `value` (what was named) | what it names isn't there |
| `bad_state` | `of` (`path`, `handle`, `hold`, `slot`, `entity`), `value` (which: as named, `""` none), `expected` (the state it needs: `absent`, `empty`, `file`, `open`, `free`...) | the call is fine, but what it acts on isn't in the state it needs |
| `limit` | `of` (`actions`, `data`, `reach`, `disk`...), `max` | over a limit (`of` a lossless queue's name: it's full) |
| `denied` | `reason`, `value` (what was refused) | not allowed |
| `fault` | `condition`, `part`, `message` | something wrong with the machine itself, not with how it was asked: a part it needs `missing` (`legs`, `thrusters`, `power`, `robotics`, `body`, `position`, `projector`, `destination`, `source`), an `io_error` (its storage failed), or an `internal_error` (the mod failed: `part` the device's type, or `board`) |
| `drifted` | `drift` | a robot off its spot |
| `network` | `reason`, `message` | the internet card's and network card's: failed in transit |
| `symbolic_link` | `at`, `target` | a disk's path met a link: the operating system goes on from it (see the [disk](/devices/disk/)) |

A `message` is information for a person, never a string to parse: its words may change. A program
decides by the why and the other fields (`condition`, `part`, `reason`), and shows the message. A
fault never carries the server's own error: an `io_error` and an `internal_error` say only
`i/o error` and `internal error`, and the details go to the server's log.

This
manual writes a method's results as the values after the leading `true`, and its failures by their
why.

```lua
local ok, size = board.invoke("sata:0", "getCapacity")
if ok then
  board.invoke("console", "write", "disk holds " .. size .. " bytes\r\n")
end
```

Values are Lua's: strings are bytes (one character a byte), numbers are integers or floats,
tables are sequences or maps.

#### The computer itself

The motherboard answers for itself too:

| Call | Gives |
|---|---|
| `board.uptime()` | ticks since it was turned on (20 a second). It's answered with no trip to the server, so it costs nothing to ask |
| `board.time()` | the world's clock, in ticks |
| `board.status()` | the bus: `{capacity, devices, saved, missing, waiting, internal}`, counts of devices |
| `board.type(address)` | a device's type; nil if there is no such device |
| `board.power()` | `{store, batteries, load}`: what the case holds, its batteries, and what the computer draws |
| `board.getPowerSensitivity()`, `board.setPowerSensitivity(percent)` | how far apart the [marks](/concepts/power/#what-a-program-sees) are at which a battery's charge is an event, 1 unless it's set; any number over 0. Setting answers `true`, or `false` and why |
| `board.hardware()` | `{caseTier, cpu = {tier, busCapacity}, memory, memoryTotal, memoryUsed}`: `memory` is a list, `{slot, tier, capacity}` a stick; bytes |
| `board.lastShutdown()` | why it last stopped, `{cause, message, time}` (see [aborts](/hardware/cpu/#aborts)) |
| `board.poweroff()`, `board.reboot()` | turns it off, or off and on again. Neither returns. They're the only clean ways to end: a program that returns from the EEPROM aborts |

The bus is an id too, `"bus"`: its `events` [queue](/concepts/queues/) says which devices `joined` and `left`.
So is the computer's power, `"power"`: its `events` say each [mark](/concepts/power/#what-a-program-sees) a battery's charge reaches.

#### For an OS that runs several programs

Five calls are for a scheduler: code that runs other code, and must get the computer back from it.
[How system calls are built](/os/syscalls/) makes a small kernel with them.

| Call | Does |
|---|---|
| `board.addstop(co)` | names a coroutine as a *stop*: when something inside it traps, or the slice of time runs out, it's frozen where it is, and the `coroutine.resume` (or `debug.thaw`) that was running it returns |
| `board.removestop(co)` | takes that back |
| `board.trap()` | the syscall instruction: freezes the code that calls it, up to the nearest stop. It returns once that coroutine is thawed; with no stop round it, at once |
| `board.expired()` | whether a slice ran out since it was last asked. A slice that runs out in the kernel's own code stops nothing, so a kernel asks this after serving a call, to give the next program its turn |
| `board.ring(id, queue, size)` | a table the board fills with a queue's items as they come, with no call to ask for them: `{head, tail, size, [1] ... [size]}`, at most 1024 slots. New items go in as `tail` grows; the program reads the ones between `head` and `tail`, the nth in slot `n % size + 1` counting from 0, and moves `head` on. When the program had taken them all, new ones also stop whatever is running inside a stop, as an interrupt does |

Two functions of `debug` go with them: `debug.isfrozen(co)` says whether a coroutine was stopped so (it didn't yield, and can't
tell), and `debug.thaw(co)` goes on with it.

## Faces

A device that takes a face takes it as a string: `front`, `back`, `left`, `right`, `up` or `down`, and answers
with the same names. They're the faces of what holds the device (a case, a hub, a robot), left and right its own, as
if it faced out of its front, so a program works however it's turned. See [Faces](/concepts/faces/).

## Interrupts

A device with something in its [queues](/concepts/queues/) raises an interrupt, which wakes a computer waiting for it. Interrupts are
level-triggered: it stays on while a queue has something unread, and goes off when a program
has read it all. See
[Interrupts](/concepts/interrupts/).

A device takes data only while a program is running on the computer that holds it. Keys typed at a
computer that is off, or a sensor's events while it is off, are dropped.

## Labels

A device's label is its item's name, the one an anvil gives. Name a disk `backups`
on an anvil and programs read `backups`; a program that labels it names the item. They are one thing, so a label goes
wherever the device goes.

- **A part, a card or a disk**: the name of the item in the slot.
- **A block**, such as a screen or a robotic piston: the block's name. It comes from the item you place and goes back
  to it when the block is broken, and it's the title of the block's window.
- **A robot**: the robot's own name, its `robotics0`'s label. A name tag gives it one too, and it shows over the robot
  as you look at it, as any named creature's does.

Programs set a label with `board.setLabel(address, label)` or, in mcos, with the [`label`](/programs/label/) program;
`""` takes it off. A label a program sets is at most 50 printable characters, as an anvil's. An item crafted alone,
a new device, has none.

## Every device

| Page | What it is |
|---|---|
| [Terminal](/devices/terminal/) | A screen and keyboard in one: write escape sequences, read keys |
| [Hard disk](/devices/disk/) | Files on an hfs disk, or bytes by offset on a raw one |
| [Disk Station](/devices/disk-station/) | Formats, wipes, clones and installs mcos on disks |
| [EEPROM](/devices/eeprom/) | The chip a computer boots from |
| [Redstone card](/devices/redstone-card/) | Reads and puts out redstone on six faces |
| [Network card](/devices/network-card/) | Frames over cables, to a card's address or to all |
| [WLAN cards](/devices/wlan-card/) | Frames through the air, with a tier's range |
| [Bluetooth card](/devices/bluetooth-card/) | Reads and sets the board a card is linked to |
| [Sound card](/devices/sound-card/) | Plays samples written to it |
| [Internet card](/devices/internet-card/) | HTTP and HTTPS requests, TCP connections and UDP datagrams, out to the real internet and in from it |
| [Operator card](/devices/operator-card/) | Runs server commands (creative only) |
| [Motion sensor](/devices/motion-sensor/) | Reports living things moving nearby |
| [Audio sensor](/devices/audio-sensor/) | Reports sounds a player there would hear |
| [Weather sensor](/devices/weather-sensor/) | Reports the weather and its changes |
| [GPS card](/devices/gps-card/) | Says where it is in the world, and the way it faces |
| [Robotic piston](/devices/robotic-piston/) | Pushes and retracts on any side |
| [Piston card](/devices/piston-card/) | A robotic piston's pushes, from a robot |
| [Robotics device](/devices/robotics/) | A bot golem's motors and hands: walks it, senses round it, uses what it holds |
| [Charging pad](/devices/charger/) | Charges a robot standing on it |
| [Crafting card](/devices/crafting-card/) | Storage and a crafting grid; a robot's programs craft with it |
| [Energy field card](/devices/energy-field-card/) | Suspends a creature or an item in a field, and moves it |
