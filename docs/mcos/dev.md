---
title: /dev and /sys
section: mcos
order: 40
---

`/dev` holds the computer's devices as files, as Linux's does: every device on the bus has one, and
a program uses the device through it. `/sys` shows what each device is and how it is now, as small text files, for the
shell. Most programs need neither by hand: the [devices library](/mcos/devices-library/) is the easy way, and this
page is what's under it.

## What is in /dev

- `console`: the board's console, which merges the terminals on the bus: every one, or [those the EEPROM lists](/devices/eeprom/#the-consoles-screens). See [Names](/concepts/names/).
- `tty`: the terminal of the process that opens it.
- `null` and `zero`: `null` takes what's written and reads as empty; `zero` reads as zero bytes.
- One file for each device on the [bus](/concepts/bus/), named by type and place: `eeprom`,
  `storage0`, `redstone0`, `network0`, `internet0`, `terminal0`, `dsp`...
  [`lsdev`](/programs/lsdev/) lists the names.

It is flat: no subfolders. An open file holds the device's **id**, not its name: it reaches that device or fails with
`ENODEV`, even if the names are rearranged while it is open.

## Three things to do with a device's file

| | What it is | Which devices |
|---|---|---|
| `sys.ioctl` | a command: the device's [methods](#a-devices-methods-are-its-ioctls), by name, tables in and out | every one |
| `sys.ioctl(fd, "next")` | the next thing the device has to say: an item of its [queues](/concepts/queues/) | every one with queues |
| `sys.read`, `sys.write` | its bytes | only [those that have bytes](#which-files-have-bytes) |

All three wait until they can be done, as on Linux, unless the file is [set not to](#a-file-that-doesnt-wait).

```lua
local sys = require("sys")
local robot = assert(sys.open("/dev/robotics0"))
local action = assert(sys.ioctl(robot, "walk", 3))        -- its number, once the robot has begun
local done = assert(sys.ioctl(robot, "next", "actions"))  -- waits for the next result
print(done.action == action, done.ok)
sys.close(robot)
```

### Which files have bytes

| File | Read | Write |
|---|---|---|
| a [terminal](/devices/terminal/) (`terminal0`), `console`, `tty` | what's typed | what it shows |
| a raw [disk](#disks) (`storage0`) | its bytes, from where the file is | the same |
| the [EEPROM](/devices/eeprom/) (`eeprom`) | its image | a new image, set as the file closes: all of it or none |
| a [sound card](#sound) (`dsp`) | none | samples, played |
| a request or a connection, answered by an [internet card](/devices/internet-card/) | what came | a connection's: what to send |

On any other device's file both fail with `EINVAL`, as on a Linux device whose driver has no read or write. A robot or a redstone
card has nothing that's a stream of bytes: its state is a table, by its `get` ioctl, or text in [`/sys`](#sys-the-devices-as-text).
(`cat /dev/robotics0` says `Invalid argument`.) A file open only to read can't be written, nor the other way round:
`EBADF`.

## A device's methods are its ioctls

Every device file's ioctls are its device's methods, by name, with the
method's arguments, in any open mode, as a Linux device's ioctls are its driver's API. The answer is
the method's (`true` for a method that answers nothing). A failure is `nil`, its why (a
word: `busy`, `fault`, `denied`...), its errno, and then the failure itself, a table of its
why and its fields (`{why = "fault", condition = "missing", part = "legs", message = "legs required"}`: each why always
has the same fields; a `message` is for a person to read, never to parse).

```lua
local sys = require("sys")
local card = assert(sys.open("/dev/network0"))
sys.ioctl(card, "setStrength", 16)       -- a WLAN card's range
print(sys.ioctl(card, "getStrength"))
sys.close(card)
```

**A command waits its turn.** A device that does [one action at a time](/concepts/interrupts/#one-action-at-a-time) (a robot,
a crafting card, a field card, a redstone card, a robotic piston, a piston card) can't take another while one runs, while a
field holds its robot, or while its results, unread, fill their queue. The ioctl waits until it can, its thread only,
then gives the command and answers. It doesn't wait for the command to end: `walk` answers as the robot sets off, and how
it went is a [result](/concepts/queues/#which-result-is-mine), by `next`. A `stop` ends what the device is doing, and the next
command waiting, whichever program's, goes. A device gone ends the wait (`ENODEV`). `sync` waits until the device has no action of its own under way.

A method whose answer is a handle (an internet card's `request` or `connect`) gives a new file descriptor, the
program's own, and the action's number. It's a file as any, with `next` and its own methods, and `sys.close` ends it,
as does the program's end.

A method only the kernel can use (a disk's `open`, whose handle stays in the kernel) isn't an ioctl: asked for, it's a
method the device doesn't have.

### The kernel's own: next

On the file of every device with [queues](/concepts/queues/), one ioctl is the kernel's own (Linux's video devices
have the same one, `VIDIOC_DQEVENT`). **`next([queue[, n]])`** gives the next thing the device has to tell: how an action went, or what happened
on it, in the order they came (`seq`). It waits for one. With a queue named, it's that queue's next item. A queue of bytes must be named, and gives at most `n`.

Each file open to read is given everything that comes after its open. At most 32
items of each queue wait in a file. With that full, a lossless queue is held up till the file is read or
closed, and the device's next action with it, and of a lossy one the file's oldest goes, counted in `lost`:
[Queues](/concepts/queues/#in-mcos) explains it, with examples. A file open only to write is given
nothing and holds nobody up; `next` on it is `EBADF`.

### An ioctl's errnos

An errno is a **string**, its Linux name, never a number: compare it with `errno == "EBUSY"`. The board has
none: there, a refused call answers `false` and the failure's table, whose `why` is the word to compare.

| errno | When | At the board: `false, failure` |
|---|---|---|
| `"EIO"` | the device itself is at fault: a part missing, an I/O error | `why` is `"fault"` |
| `"ENODEV"` | the device is gone | `why` is `"not_found"`, its `kind` `"device"` |
| `"EINVAL"` | any other refusal: a bad argument, no such method or queue, something not allowed | `why` is any other: `"bad_argument"`, `"denied"`, `"not_found"`... |
| `"EBUSY"` | on a file set `O_NONBLOCK`: the device can't take the command yet | `why` is `"busy"` or `"held"`, with the `id` and `queue` to wait for; or `"limit"`, its `of` `"actions"`: read a result |
| `"EAGAIN"` | on a file set `O_NONBLOCK`: `next` has no item, `sync` has an action under way | none: `true, nil`, and `true, false` |
| `"EPERM"` | `setLabel` on a device with nothing to keep a label on | `why` is `"denied"`, its `reason` `"not_labelable"` |
| `"EBADF"` | the descriptor isn't open; or `next` on a file open only to write | none: descriptors are mcos's |
| `"EMFILE"` | the answer is a handle, and the program has as many files open as it may | none |
| `"ENOTTY"` | the file takes no ioctls, or the ioctl's name isn't a string | none |

## A file that doesn't wait

`O_NONBLOCK`, Linux's flag, is a setting of an open file: with it, what would wait fails at once. It's given to
`sys.open`, or set and cleared with [`sys.fcntl`](/mcos/sys-api/#sysfcntlfd-command-flags):

<!-- lua-fragment -->
```lua
sys.fcntl(robot, "F_SETFL", {O_NONBLOCK = true})

local item, why, errno = sys.ioctl(robot, "next", "events")
if errno == "EAGAIN" then
  -- nothing yet
end

local number, why, errno, failure = sys.ioctl(robot, "walk", 3)
if errno == "EBUSY" then
  print(failure.why, failure.id, failure.queue)  -- busy   id:5f0c...   actions
end
```

`failure` is the board's own refusal, which says what it's busy with. A program that uses such a file asks `sys.poll` when to try
again:

| `sys.poll` asks | It's ready when |
|---|---|
| `PRI` | the device has something for the file: an item of any queue, or of those named (`{PRI = true, queues = {"actions"}}`) |
| `OUT` | the device can take a command; or a write has room (a sound card, a connection) |
| `IN` | there are bytes to read |
| (always) `HUP` | the device is gone |

Polling takes nothing: what it found is there for the next call. [Programming with sys](/mcos/sys-guide/) has whole
programs of this kind. Without the flag a program needs `sys.poll` only to wait for several things at once.

## Watching what a device gives: evtest

[`evtest`](/programs/evtest/) prints everything a device gives, a line each, as it comes, until Ctrl+C. It's how to
learn what a device says, before writing a program for it. Give it a file here, or just its name; with
nothing, it lists what it can watch and asks. Each device's page has a section on what it shows for that
device. (Linux has a program of the same name, for keyboards and mice; this one takes any device.)

After three lines about the device, a line is:

- the item's number on its device (`seq`): it only grows;
- the [queue](/concepts/queues/) it came in: `actions` (how what a program asked for went) or `events` (what
  happened);
- its fields, `event` first. A table's fields come after its name and a dot: `drift.x` is `item.drift.x`.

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

Start `evtest` with `&`, so it goes on while you drive the [robot](/devices/robotics/) from the same shell, here by its
[methods' files](#calling-a-method-from-the-shell). It walks, turns, and walks into a stone; then something shoves it a block to
its left, turning it to its right:

```
$ evtest robotics0 &
Device: robotics0, type robotics, id:4f0c2a9e-...
Queues: actions (lossless), events (lossy)
Testing ... (interrupt to exit)
$ cd /sys/class/robotics/robotics0/methods
$ echo 3 > walk
2 actions event=walk action=1 ok=true
$ echo left > turn
4 actions event=turn action=3 ok=true
$ echo 5 > walk
6 actions event=walk action=5 call.args.1=5 call.progress.1=0 call.progress.2=0 call.progress.3=0 face=front name=minecraft:stone ok=false why=blocked
7 events event=notice drift.heading=90 drift.x=1.0 drift.y=0.0 drift.z=0.0 why=shove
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
$ lua /home/robotics-watch.lua &
$ echo 3 > walk
walk: done
$ echo left > turn
turn: done
$ echo 5 > walk
walk: blocked by minecraft:stone at its front
notice: shove
  by 1.0 0.0 0.0, turned 90
```

Neither takes anything from the program driving the robot: every file open on a device is given everything. To
end one started with `&`, use [`kill`](/programs/kill/) with the number the shell said as it started (Ctrl+C is for
the program in front).

## /sys: the devices as text

`/sys` is for the shell, and for learning a device in the game, without this manual. `/sys/class` has a directory for each
kind of device on the bus, and in it a directory for each device, by its `/dev` name, as Linux's
`/sys/class` has (`/sys/class/net/eth0`):

```
$ ls /sys/class/redstone/redstone0
back  down  front  id  label  left  methods  path  queues  right  type  up
$ cat /sys/class/redstone/redstone0/front/level
7
$ echo 15 > /sys/class/redstone/redstone0/front/powered
```

A file is **one value**, as text, never Lua syntax; `-` is none. One that's a setting is set by writing it; a write to any
other fails with `EACCES`. Each read or write is one call of the device's method, which the device takes or refuses as ever, and
which waits its turn as an ioctl does.

Every device has:

- `type`, `id`, `path` (its slot, or `-` when it's cabled) and `label`, which can be written;
- `methods`, a file for each of its methods (below);
- `queues`, a directory for each of its [queues](/concepts/queues/), with a file each for `lossless` (`true` or `false`),
  `capacity`, `used` (items, or bytes, waiting in the device now) and `doc`.

And its kind's own:

| Kind | Files | Can be written |
|---|---|---|
| `bluetooth` | `link` (the board it links to), `board` (the one it's in) | `link` (`-`: to none) |
| `charger` | `state` (`charging`, `idle`), `docked` (the board on it), `buffer`, `capacity` | |
| `crafting` | `items`: a line a slot with something in it, `1 minecraft:stick 4` | |
| `disk_station` | `target/` and `source/`, each `tier`, `mode`, `used`, `capacity`, `label` | |
| `field` | `state` (`idle`, `holding`, `moving`), `held/` with `name`, `id` and `at` | |
| `network` | `address`, `strength` (a WLAN card's), `wake` | `strength`, `wake` |
| `redstone` | a directory a face, `front/` to `down/`, each `level` (the signal there) and `powered` (what the card puts out) | `powered` |
| `robotics` | `state`, `legs`, `pathfinding`, and `position`, `planned` and `drift`: x, y, z and heading | `pathfinding`, `position` |
| `sound` | `rate`, `encoding`, `channels`, `block`, `delay` | |
| `storage` | `capacity`, `used`, `mode` | |
| `terminal` | `size`: columns and rows | |
| `weather` | `weather`: `clear`, `rain`, `snow` or `thunder` | |
| `gps` | `x`, `y`, `z` and `heading`: where its computer is in the world, and the way it faces | |

Each device's page says what they mean. What a device does over time isn't here: that's [`evtest`](#watching-what-a-device-gives-evtest).

### Calling a method from the shell

Reading a method's file says its arguments and what it does, from the device's own description:

```
$ cat /sys/class/robotics/robotics0/methods/walk
walk(forward[, right[, up]])
    walks that far from where its last command left it, in its own frame
    (forward the way it faces, right to its right, up its elevation's change,
    whole blocks), facing as it was. ...
```

Writing a line to it calls it, the line's words its arguments:

```
$ echo 3 > /sys/class/robotics/robotics0/methods/walk
$ echo true > /sys/class/robotics/robotics0/methods/land
$ echo > /sys/class/robotics/robotics0/methods/stop
$ echo '"time set day"' > /sys/class/operator/operator0/methods/command
```

- A word that's a number is a number, and `true` and `false` are themselves, as Lua writes them. Any other is text.
- Text with spaces in it goes in double quotes, as one argument (`\"` is a quote inside it). The shell takes quotes of its own away, so
  put single ones round the whole.
- An empty line is no arguments.

The write waits its turn and fails if the device refuses the call (`echo` says why, and exits 1); how an action went comes in the device's
`actions` queue, where `evtest` shows it. Any other answer isn't kept: a method called for what it answers
is an ioctl's job. So is one that takes a table, such as the redstone card's `set`: a line has no tables, so the card refuses
it (`Invalid argument`), and its `powered` files are the way from the shell.

Linux has no such directory, as its drivers' methods have no names a program can list; the rest of `/sys/class` is as Linux's. Linux
has a `/sys/devices` tree too, by where each device is attached; mcos's bus is flat, so there's only the class tree.

### The computer itself

`/sys/class/power_supply` has the computer's power, as Linux's: a directory for each battery in a bay
(`BAT0`, `BAT1`, type `Battery`) and one for the case's own store, the one it runs on and its batteries
fill (`case`, type `UPS`), each with `status` (`Full`, `Charging`, `Discharging`, `Not charging`),
`capacity` (percent), `energy_now` and `energy_full` (µWh), and the case's `power_now` (µW: what the
computer draws now). A power unit a tick is a watt. An infinite battery has only its `capacity`, 100.

[Watch](/mcos/sys-api/#sysinotify--fd-syswatchfd-path) a battery's directory, or its `capacity`, and a read gives
`MODIFY /sys/class/power_supply/BAT0/capacity` at each whole percent its charge reaches. `case/sensitivity` is how far
apart those are, in percent, for every battery; write it to [set it](/concepts/power/#what-a-program-sees). Linux has no such file, and
says a battery's changes by udev.

```sh
cat /sys/class/power_supply/case/capacity
cat /sys/class/power_supply/BAT0/status
```

`/sys/firmware/efi/efivars` has the EEPROM's boot variables, a file each (`Boot0001`, `BootOrder`,
`BootNext`, `BootCurrent`, `ConOut`, `RestoreOnPowerLoss`), as Linux's efivarfs; see [EEPROM](/devices/eeprom/) and
[`efibootmgr`](/programs/efibootmgr/). `/sys/firmware/last_shutdown` has why the computer last
stopped (`cause`, `message`, `time`), as its board recorded it; see [aborts](/hardware/cpu/#aborts).

## Devices coming and going

A device joining the bus makes its file appear in `/dev`, and one leaving takes it away, so
inotify reports them as any directory's changes: `CREATE /dev/charger0`, `DELETE /dev/charger0`
(a name passing to another device, as `storage1` becomes `storage0` when `storage0` goes, is both).
A program waits for a device with a watch on `/dev`, or with `devices.wait`: see
[the devices library](/mcos/devices-library/).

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
file. The card does not record, so it has no bytes to read (`EINVAL`); opened to read, it gives the
card's [events](/devices/sound-card/#events), how full its buffer is, by `next`, and opened only to read it leaves what's playing alone. Its `ioctl`s are OSS's names:

| ioctl | Argument | Does |
|---|---|---|
| `SNDCTL_DSP_SPEED` | a rate | sets and answers the rate |
| `SNDCTL_DSP_SETFMT` | `AFMT_U8`, `AFMT_S16_LE` or `AFMT_IMA_ADPCM` | sets and answers the format |
| `SNDCTL_DSP_CHANNELS` | 1 or 2 | sets and answers the channels |
| `SNDCTL_DSP_GETODELAY` | | the bytes queued |
| `SNDCTL_DSP_RESET` | | drops what is queued |
| `SNDCTL_DSP_SYNC` | | waits until all that was queued has played |

An ADPCM block's size (WAV's block align), which OSS never had, is the card's own method:
`sys.ioctl(fd, "setFormat", {block = 1024})`. [`aplay`](/programs/aplay/) plays WAV files.

## When the file closes, when the device goes

- **A program's files close as it ends**, however it ends, so an EEPROM's image written and never closed is set then.
- **A device that leaves the bus** makes its open files' calls fail with `ENODEV`, once what had come before is read. Put
  it back, and the same file goes on with it.
- **A device's driver costs no memory until it's used.** What makes a kind's `/sys` files is a small file in `/lib/modules/drivers`,
  loaded the first time one is looked at.

When every program is waiting, the kernel sleeps the computer until the first device's [interrupt](/concepts/interrupts/).
[How system calls are built](/os/syscalls/) shows how.
