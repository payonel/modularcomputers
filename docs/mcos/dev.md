---
title: /dev
section: mcos
order: 40
---

`/dev` holds the computer's devices as files, as Linux's does: every device on the bus has one, and
it is how a program uses the device. It is flat: no subfolders.

## What is there

- `console`: the board's console, which merges every terminal on the bus. See [Names](/concepts/names/).
- `tty`: the terminal of the process that opens it.
- `null` and `zero`: `null` takes what's written and reads as empty; `zero` reads as zero bytes.
- One file for each device on the [bus](/concepts/bus/), named by type and place: `eeprom`,
  `storage0`, `redstone0`, `network0`, `internet0`, `terminal0`, `dsp`...
  [`lsdev`](/programs/lsdev/) lists the names.

An open file holds the device's **id**, not its name: it reaches that device or fails with
`ENODEV`, even if the names are rearranged while it is open.

## A device's methods are its ioctls

Every device file's ioctls are its device's [methods](/concepts/bus/), by name, with the
method's arguments, in any open mode, as a Linux device's ioctls are its driver's API. The answer is
the method's (`true` for a method that answers nothing); a method's failure is `nil`, its why (a
word: `busy`, `fault`, `denied`...), its errno, and then the failure itself, a table of its
why and its fields (`{why = "fault", condition = "missing", part = "legs", message = "legs required"}`: each why always
has the same fields; a `message` is for a person to read, never to parse). The errno says which
[kind of failure](#an-ioctls-errnos) it is. A line written to the file fails with the same ones, but waits
rather than fail with `EBUSY`.

```lua
local sys = require("sys")
local card = assert(sys.open("/dev/network0"))
sys.ioctl(card, "setStrength", 16)       -- a WLAN card's range
print(sys.ioctl(card, "getStrength"))
sys.close(card)
```

### An ioctl's errnos

An errno is a **string**, its Linux name, never a number: compare it with `errno == "EBUSY"`. The board has
none: there, a refused call answers `false` and the failure's table, whose `why` is the word to compare.

| errno | When | At the board: `false, failure` |
|---|---|---|
| `"EBUSY"` | the device can't take the action yet: another runs, a field holds its robot, or its results are unread. `sys.poll`'s `OUT` says when it can | `why` is `"busy"` or `"held"`, with the `id` and `queue` to wait for; or `"limit"`, its `of` `"actions"`: read a result |
| `"EIO"` | the device itself is at fault: a part missing, an I/O error; or its queue has nothing more to give, and says why | `why` is `"fault"`; a queue's read, its own why |
| `"ENODEV"` | the device is gone | `why` is `"not_found"`, its `kind` `"device"` |
| `"EINVAL"` | any other refusal: a bad argument, no such method or queue, something not allowed | `why` is any other: `"bad_argument"`, `"denied"`, `"not_found"`... |
| `"EPERM"` | `setLabel` on a device with nothing to keep a label on | `why` is `"denied"`, its `reason` `"not_labelable"` |
| `"EBADF"` | the descriptor isn't open; or `read` or `listen` on a file open only to write | none: descriptors are mcos's |
| `"EMFILE"` | the answer is a handle, and the program has as many files open as it may | none |
| `"ENOTTY"` | the file takes no ioctls, or the ioctl's name isn't a string | none |

The same refusal, in mcos and at the board:

<!-- lua-fragment -->
```lua
local number, why, errno, failure = sys.ioctl(fd, "walk", 3)
if errno == "EBUSY" then
  print(failure.why, failure.id, failure.queue)  -- busy   id:5f0c...   actions
end
```

<!-- lua-fragment -->
```lua
local ok, answer = board.invoke(robot, "walk", 3)
if not ok and answer.why == "busy" then
  print(answer.why, answer.id, answer.queue)     -- busy   id:5f0c...   actions
end
```

Two ioctls are the kernel's own, on the file of every device with [queues](/concepts/queues/):

- **`read([queue[, n]])`** gives the next item of a queue, or, with none named, of any the file listens to,
  in the order they came (`seq`); `nil` when there's none yet. A queue of bytes must be named, and gives at
  most `n`.
- **`listen([queue, ...])`** says which queues the file is given, and polled for, from now on; with none
  named, all of them.

**None of these wait**: a device file's ioctls are its device's methods, which
[never do](/concepts/interrupts/#device-calls-never-wait). `sys.poll` is the wait, and with it you write
your own loops. The [devices library](/mcos/devices-library/) has these same calls with the waiting done,
which is what most programs want.

The file is ready for `sys.poll`'s `PRI` while there's something for it to read: of any queue it listens to,
or, with a list of queues named (`{PRI = true, queues = {"actions"}}`), of those. Each file open to read is
given everything that comes after its open, so a program and a `cat` each see it all, and at most 32
items of each queue wait in a file. With that full, a lossless queue is held up till the file is read or
closed, everyone's next action with it, and of a lossy one the file's oldest goes, counted in `lost`:
[Queues](/concepts/queues/#in-mcos) explains it, with examples. A file open only to write is given
nothing and holds nobody up; `read` and `listen` on it are `EBADF`. The methods and queues each device has
are on its page.

```lua
local sys = require("sys")
local robot = assert(sys.open("/dev/robotics0"))
local action = assert(sys.ioctl(robot, "walk", 3))
local done = sys.ioctl(robot, "read", "actions")
while not done do  -- (nil: nothing yet)
  sys.poll({[robot] = {PRI = true, queues = {"actions"}}})  -- sleeps until there's a result
  done = sys.ioctl(robot, "read", "actions")
end
print(done.action == action, done.ok)
```

A method whose answer is a handle (an internet card's `request` or `connect`) gives a new file descriptor, the
program's own, and the action's number: its queues are read with the same `read` and `listen`, the queue always named, and
`sys.close` ends it, as does the program's end.

A device that does [one action at a time](/concepts/interrupts/#one-action-at-a-time) (a robot,
a crafting card, a field card, a redstone card, a robotic piston) can't take an ioctl that's an action
while another runs, while a field holds its robot, or while its results, unread, fill their
[queue](/concepts/queues/): it fails with `EBUSY`. Its file is ready for `sys.poll`'s `OUT` when it can
take one, and its `sync` ioctl says whether it's idle (`true` or `false`).

<!-- lua-fragment -->
```lua
-- Gives the robot an action once it can take it: what robot.walk(3) does in the devices library.
local action, why, errno = sys.ioctl(robot, "walk", 3)
while errno == "EBUSY" do
  sys.poll({[robot] = {OUT = true}})
  action, why, errno = sys.ioctl(robot, "walk", 3)
end
```

**A line written to the file waits its turn**, as a write does: the calling thread only, until the device
takes it, so lines written in a row happen in order. A `stop` of the device (a line `stop` too) ends those
waits, `ECANCELED`, and a device gone ends them, `ENODEV`. A last line written with no end goes as the file
closes: its close waits for a busy device as a write would, and so does a process ending with the file
still open: it ends once the line has gone, as Linux's exit closes its files (a `kill -9` drops it).

## Watching what a device gives: evtest

[`evtest`](/programs/evtest/) prints everything a device gives, a line each, as it comes, until Ctrl+C. It's how to
learn what a device says, before writing a program for it. Give it a file here, or just its name; with
nothing, it lists what it can watch and asks. Each device's page has a section on what it shows for that
device. (Linux has a program of the same name, for keyboards and mice; this one takes any device.)

After three lines about the device, a line is:

- the item's number on its device (`seq`): it only grows;
- the [queue](/concepts/queues/) it came in: `actions` (how what a program asked for went) or `events` (what
  happened);
- its fields, `event` first. A table's fields come after its name and a dot: `drift.right` is `item.drift.right`.

### The keyboard

Keys are read from your terminal, `/dev/tty`. `evtest` shows each one as it goes down, repeats and comes up, Shift
and Ctrl alone too. Here Shift+`a`, then the up arrow. The first line is the Enter that started it, coming up. Ctrl+C
ends it:

```
$ evtest /dev/tty
Device: /dev/tty, a terminal line
Testing ... (interrupt to exit)
release key=13 (enter) bytes="\27[13;1:3u"
press   key=57441 (left shift) mods=shift bytes="\27[57441;2u"
press   key=97 (a) mods=shift text="A" bytes="\27[97;2;65u"
release key=97 (a) mods=shift bytes="\27[97;2:3u"
release key=57441 (left shift) bytes="\27[57441;1:3u"
press   key=(up) bytes="\27[A"
release key=(up) bytes="\27[1;1:3A"
```

- `key` is the key itself, its number and name: `a` is 97 with Shift or without. A few keys have only a name, as
  terminals never gave them a number.
- `mods` is what was held with it, and `text` what it typed.
- `bytes` is what a program reads for it, as a Lua string.

**If you know OpenComputers and OpenOS,** `press` is `key_down` and `release` is `key_up`. Two things are different:

- **A program has to ask for them.** A terminal starts as every Linux terminal does: a key sends its character as it
  goes down (an arrow, a short sequence starting with escape), and nothing as it comes up. That's all most programs
  need, and `evtest -a` shows it. Writing `ESC [ > 27 u` asks for the rest. It's from the *kitty keyboard protocol*,
  which many of today's Linux terminals have, and `ESC [ < u` puts the keyboard back.
- **There's no `/dev/keyboard0`.** The screen and its keyboard are one device, a [terminal](/devices/terminal/), and
  the console reads its keys for whichever program is in front. That's why you watch `/dev/tty`, not
  `/dev/terminal0`.

The same keys as most programs get them:

```
$ evtest -a /dev/tty
Device: /dev/tty, a terminal line
Testing ... (interrupt to exit)
data "A"
data "\27[A"
```

Key down and up in a program of your own:

```lua
{% include terminal-keys.lua %}
```

With the same keys, then `q`:

```
$ lua terminal-keys.lua
up 13u
down 57441u
down 97u typed A
up 97u
up 57441u
down A
up 1A
down 113u typed q
```

A program that ends without putting the keyboard back leaves the shell getting these sequences too, so put it back
however the program ends. Escape never comes, either way: it closes the screen's view.

### A robot

Start `evtest` with `&`, so it goes on while you drive the [robot](/devices/robotics/) from the same shell. Here it
walks, turns, and walks into a stone; then something shoves it a block to its left, turning it to its right:

```
$ evtest robotics0 &
Device: robotics0, type robotics, id:4f0c2a9e-...
Queues: actions (lossless), events (lossy)
Testing ... (interrupt to exit)
$ echo walk 3 > /dev/robotics0
2 actions event=walk action=1 ok=true
$ echo turn left > /dev/robotics0
4 actions event=turn action=3 ok=true
$ echo walk 5 > /dev/robotics0
6 actions event=walk action=5 call.args.1=5 call.args.2=0 call.args.3=0 call.progress.1=0 call.progress.2=0 call.progress.3=0 face=front name=minecraft:stone ok=false why=blocked
7 events event=notice drift.forward=0.0 drift.heading=90 drift.right=-1.0 drift.up=0.0 why=shove
```

- `action=1` is the number `walk` answered with when it was given, and the result has the next number, 2. So a
  program knows which walk a result is for.
- The second walk is `blocked`: `call.args` is what was asked for (5 forward), `call.progress` how far it got.
- Nobody asked for the shove, so it's in `events`, with how far the robot is now from where its last
  action left it.

The same in a program of your own, picking out the fields it cares about:

```lua
{% include robotics-watch.lua %}
```

```
$ lua robotics-watch.lua &
$ echo walk 3 > /dev/robotics0
walk: done
$ echo turn left > /dev/robotics0
turn: done
$ echo walk 5 > /dev/robotics0
walk: blocked by minecraft:stone at its front
notice: shove
  forward 0.0, right -1.0, turned 90
```

Neither takes anything from the program driving the robot: every file open on a device is given everything. To
end one started with `&`, use [`kill`](/programs/kill/) with the number the shell said as it started (Ctrl+C is for
the program in front).

## /sys: what a device is and can do

So a device can be learned in the game, without this manual, `/sys/class` has a directory for each
kind of device on the bus, and in it a directory for each device, by its `/dev` name, as Linux's
`/sys/class` has (`/sys/class/net/eth0`). In a device's directory, its attributes are small
read-only files (`type`, `id`, `path`: its slot, or `-` when it's cabled; `label`), and `methods`
has a file for each of its methods (its file's ioctls): the method's arguments and what it does,
from the device's own descriptions. `queues` has a directory for each of its [queues](/concepts/queues/),
with a file each for `lossless` (`true` or `false`), `capacity`, `used` (items, or bytes, waiting in the
device now) and `doc`. A method only the kernel can use (a disk's `open`, whose handle
stays in the kernel) is neither listed there nor an ioctl: asked for, it's a method the device doesn't have. Linux has a `/sys/devices` tree too, by where each device is
attached; mcos's bus is flat, so there's only the class tree.

```sh
ls /sys/class
ls /sys/class/robotics
cat /sys/class/robotics/robotics0/id
ls /sys/class/robotics/robotics0/methods
cat /sys/class/robotics/robotics0/methods/walk
cat /sys/class/robotics/robotics0/queues/actions/capacity
```

```
walk(forward[, right[, up]])
    walks that far from where its last command left it, in its own frame
    (forward the way it faces, right to its right, up its elevation's change,
    whole blocks), facing as it was. ...
```

Programs read them as any files; the [devices library](/mcos/devices-library/) does it for you.

`/sys/class/power_supply` has the computer's power, as Linux's: a directory for each battery in a bay
(`BAT0`, `BAT1`, type `Battery`) and one for the case's own store, the one it runs on and its batteries
fill (`case`, type `UPS`), each with `status` (`Full`, `Charging`, `Discharging`, `Not charging`),
`capacity` (percent), `energy_now` and `energy_full` (µWh), and the case's `power_now` (µW: what the
computer draws now). A power unit a tick is a watt. An infinite battery has only its `capacity`, 100.

```sh
cat /sys/class/power_supply/case/capacity
cat /sys/class/power_supply/BAT0/status
```

`/sys/firmware/efi/efivars` has the EEPROM's boot variables, a file each (`Boot0001`, `BootOrder`,
`BootNext`, `BootCurrent`, `RestoreOnPowerLoss`), as Linux's efivarfs; see [EEPROM](/devices/eeprom/) and
[`efibootmgr`](/programs/efibootmgr/). `/sys/firmware/last_shutdown` has why the computer last
stopped (`cause`, `message`, `time`), as its board recorded it; see [aborts](/hardware/cpu/#aborts).

## Devices coming and going

A device joining the bus makes its file appear in `/dev`, and one leaving takes it away, so
inotify reports them as any directory's changes: `CREATE /dev/charger0`, `DELETE /dev/charger0`
(a name passing to another device, as `storage1` becomes `storage0` when `storage0` goes, is both).
A program waits for a device with a watch on `/dev`, or with `devices.wait`: see
[the devices library](/mcos/devices-library/).

## How a file behaves

Reading gives what the device's `get` returns, taken at the first read. What you write goes to the
device's `set`, all of it in one call, when the file is closed; the device decides what that
means (replace, append...). A device whose data is a table has a driver that makes its file text:
its read is a line or a few, from the methods that say its state, and each line written is a
call of one of the device's methods, by the method's own name, then its arguments, the same names
as its methods and ioctls, with no exceptions (`walk 3` is `walk(3)`; `true` and `false` as Lua
writes them; an argument left off is the method's own default), the method and nothing standing
in for it. A line that isn't a call fails the write with `EINVAL`. A device with nothing to read gives what it is: its type, id, path, label
and methods, a line each. A write to a device that can't be set, or a read from one that can't
be read, fails with `EACCES`. The kernel does not let a read-only open write, or the other way round.

The [EEPROM](/devices/eeprom/)'s file is its image: write it to reflash the chip. Everything
written is kept until the file is closed, and then applied all or nothing, as a firmware load
commits. (A program that ends closes its files, so this happens at the latest then.)

A device whose data is a table, not text, has a **driver**: a small file in `/lib/modules/drivers/`
named for the device's type, which turns it into text. mcos looks for the driver the first time a file
of that type is opened, so a type costs no memory until it is used. A driver's text is always text, as
a sysfs file is: lines and words, never Lua syntax.

## Drivers

**Redstone card.** A read gives a line a face, `face level powered`: the signal now on that face
(coming in or put out) and how much of it this card puts out. A line written is `set`'s call,
`set face powered`, a face and its signal in pairs, as many as you like in one call
(`set north 15 south 0`), and takes effect at once. Faces are named as in [Faces](/concepts/faces/).

```
$ cat /dev/redstone0
north 7 7
south 0 0
...
$ echo "set front 15" > /dev/redstone0
```

**Bluetooth card.** A read gives two lines, `link <id>` (the board it links to, `-` for none) and
`board <id>` (the board it is in). A line written is `setLink`'s call: `setLink <id>` relinks it,
`setLink` alone unlinks it.

**Crafting card.** A read gives a line for each slot that holds something, `minecraft:stick 4`. A
line written is `drop`'s call, `drop [face] [slot [count]]`: its storage (or a slot of it) dropped
at a face of the robot, below it when none is given.

**Disk Station.** A read gives a line for each slot: `target 2 hfs 40960 4194304 backups`
(its disk's tier, mode, bytes used, capacity and label) or `source -` for an empty slot. A line
written names an action: `format`, `wipe`, `clone`, `install` or `update`.

**Operator card.** A line written is `command`'s call, `command <text>`: everything after
`command` is the server command it runs, as a command block does (a leading `/` is allowed). A read
gives its log, a line a command it ran, from the file's open on.

**Robotics.** A read says what the robot is doing, where it is, and where its last command left it. A line
written is a method's call: `walk 3`, `turn left`, `stop`. See [Robotics](/devices/robotics/).

**Energy field card.** A read says what it's doing, what it holds and where. A line written is a method's
call: `capture self`, `move 0 0 3`, `release`, `stop`. See the
[energy field card](/devices/energy-field-card/).

**Charging pad.** Read-only: `charging` or `idle`, the id of what's docked (`-` for nothing), and its buffer
out of its capacity. See the [charging pad](/devices/charger/).

**Robotic piston.** Its results, a line as each move ends: `push ok`, `retract failed stopped`. See the
[robotic piston](/devices/robotic-piston/).

**Network card, WLAN card.** Read-only: its traffic, a line a frame, in or out: the other card's
address (or `broadcast`), how far it is, the frame's size and how it went (`taken`; a refusal's
why and its fields, `limit data` and its capacity; a broadcast's: how many took it). The card keeps the newest, as many as its `events` queue holds; if some went before they were read, the
next says how many, `lost`. The frames themselves are read
through [sockets](/mcos/networking/).

```
out 5f0c2a9e-... 3.0m 42 taken
in 5f0c2a9e-... 3.0m 17 taken
out broadcast - 4 2 took it
```

**Internet card.** Read-only: its access log, a line a request as it ended (method, URL, status,
time, bytes) and a line a connection as it connected, or didn't. See the [internet card](/devices/internet-card/).

**Motion sensor, audio sensor, weather sensor.** Read-only; an event a line, from the file's open
on, and a read with none waiting waits for one, as a keyboard does.

- motion: `name forward right up`, e.g. `minecraft:pig 1.5 -3.0 0.0`
- audio: `name forward right up`, e.g. `minecraft:entity.pig.ambient 1.5 -3.0 0.0`
- weather: the weather now: `clear`, `rain`, `snow` or `thunder`

Positions are in blocks from the computer's middle, in its own frame: forward the way its front faces,
right to its own right. If events were dropped before this file read them (the sensor's queue full, or
the file's own buffer), a line `lost n` comes before the next one, as an input device's `SYN_DROPPED` does.

See the device pages for the details of each: [redstone card](/devices/redstone-card/),
[Bluetooth card](/devices/bluetooth-card/), [Disk Station](/devices/disk-station/),
[operator card](/devices/operator-card/), [motion sensor](/devices/motion-sensor/),
[audio sensor](/devices/audio-sensor/), [weather sensor](/devices/weather-sensor/).

## Disks

A disk's file (`storage0`) is its bytes, as a block device is: read, written and sought by byte
offset. A raw disk can be used this way. An *hfs* disk, which has a filesystem, refuses it with
`EMEDIUMTYPE` (Linux would let a mounted disk's bytes be read; this is mcos's choice). Past the
disk's end, a read gives nothing and a write fails with `ENOSPC`. A read-only disk refuses writes
with `EROFS`.

## Sound

A [sound card](/devices/sound-card/)'s file is OSS's `/dev/dsp` (`dsp`, then `dsp1`). What you write
plays, and a write waits while the card's buffer (one second) is full. An open to write starts at OSS's
defaults (8000 samples a second, unsigned 8-bit, mono), so `cat file.raw > /dev/dsp` plays a raw
file. The card does not record, so reading the file's bytes fails (`EBADF`); opened to read, it gives the
card's [events](/devices/sound-card/#events), how full its buffer is, and opened only to read it leaves what's playing alone. Its `ioctl`s are OSS's names:

| ioctl | Argument | Does |
|---|---|---|
| `SNDCTL_DSP_SPEED` | a rate | sets and answers the rate |
| `SNDCTL_DSP_SETFMT` | `AFMT_U8`, `AFMT_S16_LE` or `AFMT_IMA_ADPCM` | sets and answers the format |
| `SNDCTL_DSP_CHANNELS` | 1 or 2 | sets and answers the channels |
| `SNDCTL_DSP_GETODELAY` | | the bytes queued |
| `SNDCTL_DSP_RESET` | | drops what is queued |
| `SNDCTL_DSP_SYNC` | | whether all that was queued has played (it doesn't wait, as no device's ioctl here does; the library's `devices.sync` waits) |

An ADPCM block's size (WAV's block align), which OSS never had, is the card's own method:
`sys.ioctl(fd, "setFormat", {block = 1024})`. [`aplay`](/programs/aplay/) plays WAV files.

## Polling and waiting

A device file can be polled with `sys.poll` (see [The sys library](/mcos/sys-api/)). A file that reads as a
device's state (a redstone card's) is always readable, and reports what comes in its queues as `PRI`, as
a GPIO's sysfs value does. Seeking it back to its start reads the state anew, so what the world changed
until then is in it: those items of its lossy queues go, and `PRI` with them. A result never does, so
**a program that polls such a file and doesn't read results listens only to `events`**:

```lua
local sys = require("sys")
local card = assert(sys.open("/dev/redstone0"))
sys.ioctl(card, "listen", "events")
while true do
  sys.poll({[card] = {PRI = true}})
  sys.lseek(card, 0, "set")
  print(sys.read(card, 4096))
end
```

A file that reads as what comes in its device's queues (a sensor's, a piston's, a card's log) is readable while an
item waits. **It reads what comes from the moment it's opened, never what came before** (as Linux's
event devices do), so a `cat` or a `tail -f` left running shows what happens, as it happens. When a program blocks on a device and nothing else has work, the
kernel sleeps the computer until the device's [interrupt](/concepts/interrupts/).
