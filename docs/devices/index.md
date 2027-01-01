---
title: Devices
section: Devices
order: 0
---

A device is anything on a computer's [bus](/concepts/bus/): a terminal, a disk, a card, a sensor, a
piston. This section is the programming reference for every one: what it is called, which methods
it has, what its queues hold, and what its file in `/dev` does. For how a device is built,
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
| `actuator` | [Robotic piston](/devices/robotic-piston/) |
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

### In mcos: files in /dev

Programs under [mcos](/mcos/) never call a device directly. The kernel owns every device and shows
every one as a file in [/dev](/mcos/dev/). You open a file, read it, write it, or poll it, as on
Linux, and the [devices library](/mcos/devices-library/) gives it as a table of its methods:
`piston.push("front")`. Under that, the file's ioctls are the methods by name (`sys.ioctl(fd, "push",
"front")`), for a program that wants to do its own waiting. Each device page has an *In mcos* section saying what its file does.

```sh
lsdev -i
cat /dev/redstone0
echo "set north 15" > /dev/redstone0
```

A device whose data is a table (a redstone card, a sensor) has a driver that turns it into text: a
line a face, an event a line. A line written to a device's file is a call of one of its methods,
by the method's own name, then its arguments, as its ioctl is (`set north 15` is
`set({north = {powered = 15}})`); a line that isn't one fails the write with `EINVAL`. A device
with no data says what it is when read (its type, id and
methods), and is used through its methods. A network card's data goes through sockets
([Networking](/mcos/networking/)); its file is its traffic. Terminals are merged into the console
(`/dev/console`).

For everything else mcos offers (processes, sockets, polling), see the [sys API](/mcos/sys-api/).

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
crafting card, a field card, a redstone card, a robotic piston) runs [one action at a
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

## Faces

A device that takes a face takes it as a string. Either a world name (`north`, `south`, `east`,
`west`, `up`, `down`), or a name relative to the front of the block the device is in (`front`,
`back`, `left`, `right`, left and right the block's own, as if it faced out of its front). A program written
with relative names works however the block is turned. Devices answer with world names. See
[Faces](/concepts/faces/).

## Interrupts

A device with something in its [queues](/concepts/queues/) raises an interrupt, which wakes a computer waiting for it. Interrupts are
level-triggered: it stays on while a queue has something unread, and goes off when a program
has read it all. See
[Interrupts](/concepts/interrupts/).

A device takes data only while a program is running on the computer that holds it. Keys typed at a
computer that is off, or a sensor's events while it is off, are dropped.

## Labels

A device on an item can carry a label, which stays on the item. Programs set it with
`board.setLabel(address, label)` or, in mcos, with the `label` program. A label is at most 32
printable characters. A device with no item to keep it on cannot have one.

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
| [Internet card](/devices/internet-card/) | HTTP and HTTPS requests, and TCP connections, to the real internet |
| [Operator card](/devices/operator-card/) | Runs server commands (creative only) |
| [Motion sensor](/devices/motion-sensor/) | Reports living things moving nearby |
| [Audio sensor](/devices/audio-sensor/) | Reports sounds a player there would hear |
| [Weather sensor](/devices/weather-sensor/) | Reports the weather and its changes |
| [Robotic piston](/devices/robotic-piston/) | Pushes and retracts on any side |
| [Robotics device](/devices/robotics/) | A bot golem's motors and hands: walks it, senses round it, uses what it holds |
| [Charging pad](/devices/charger/) | Charges a robot standing on it |
| [Crafting card](/devices/crafting-card/) | Storage and a crafting grid; a robot's programs craft with it |
| [Energy field card](/devices/energy-field-card/) | Suspends a creature or an item in a field, and moves it |
