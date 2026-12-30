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
word: `busy`, `fault`, `denied`...), `EINVAL`, and then the failure itself, a table of its
why and its fields (`{why = "fault", condition = "missing", part = "legs", message = "legs required"}`: each why always
has the same fields; a `message` is for a person to read, never to parse); a device gone is `ENODEV`.
A command refused because its device's unread ends fill it (`{why = "limit", of = "events", max}`)
is `EAGAIN` instead: read its events, then give it again (see
[Interrupts](/concepts/interrupts/#no-end-is-ever-lost)).

```lua
local sys = require("sys")
local card = assert(sys.open("/dev/network0"))
sys.ioctl(card, "setStrength", 16)       -- a WLAN card's range
print(sys.ioctl(card, "getStrength"))
sys.close(card)
```

A device's file is ready for `sys.poll`'s `PRI` while the device has news: its interrupt came
since the file was last read, or an event waits in the file. Each file open on a device gets every
event the device has, from the file's open on (a program and a `cat` each see them all; at most
32 wait in a file, and with one full mcos takes no more of the device's till it's read or closed:
they wait in the device, nothing dropped), and the file's `pull` ioctl takes from its own. The methods each device has are on its page.

A device that does [one command at a time](/concepts/interrupts/#one-command-at-a-time) (a robot,
a crafting card, a field card, a redstone card, a robotic piston) makes an ioctl or a write given while it's busy
wait, the calling thread only, until the device takes it: so commands given in a row happen in
order. A `stop` of the device (a line `stop` too) ends those waits, `ECANCELED`, and a device gone
ends them, `ENODEV`. A last line written with no end goes as the file closes: its close waits for a
busy device as a write would, and so does a process ending with the file still open: it ends once
the line has gone, as Linux's exit closes its files (a `kill -9` drops it). Its `sync` ioctl waits until its queue is
empty, nothing pending, as OSS's `SNDCTL_DSP_SYNC` waits for a sound card's: `true`, taking none of
its events (they say how its commands went).

## /sys: what a device is and can do

So a device can be learned in the game, without this manual, `/sys/class` has a directory for each
kind of device on the bus, and in it a directory for each device, by its `/dev` name, as Linux's
`/sys/class` has (`/sys/class/net/eth0`). In a device's directory, its attributes are small
read-only files (`type`, `id`, `path`: its slot, or `-` when it's cabled; `label`), and `methods`
has a file for each of its methods (its file's ioctls): the method's arguments and what it does,
from the device's own descriptions. A method only the kernel can use (a disk's `open`, whose handle
stays in the kernel) is neither listed there nor an ioctl: asked for, it's a method the device doesn't have. Linux has a `/sys/devices` tree too, by where each device is
attached; mcos's bus is flat, so there's only the class tree.

```sh
ls /sys/class
ls /sys/class/robotics
cat /sys/class/robotics/robotics0/id
ls /sys/class/robotics/robotics0/methods
cat /sys/class/robotics/robotics0/methods/walk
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

**Robotic piston.** Its events, a line as each move ends: `push ok`, `retract failed stopped`. See the
[robotic piston](/devices/robotic-piston/).

**Network card, WLAN card.** Read-only: its traffic, a line a frame, in or out: the other card's
address (or `broadcast`), how far it is, the frame's size and how it went (`taken`; a refusal's
why and its fields, `limit frames` and the depth; a broadcast's: how many took it). The card keeps as many as its [ring depth](/concepts/interrupts/) (each that pushed an older one out saying `lost`). Its data is read
through [sockets](/mcos/networking/).

```
out 5f0c2a9e-... 3.0m 42 taken
in 5f0c2a9e-... 3.0m 17 taken
out broadcast - 4 2 took it
```

**Internet card.** Read-only: its access log, a line a request as it ended (method, URL, status,
time, bytes). See the [internet card](/devices/internet-card/).

**Motion sensor, audio sensor, weather sensor.** Read-only; an event a line, from the file's open
on, and a read with none waiting waits for one, as a keyboard does.

- motion: `name forward right up`, e.g. `minecraft:pig 1.5 -3.0 0.0`
- audio: `name forward right up`, e.g. `minecraft:entity.pig.ambient 1.5 -3.0 0.0`
- weather: the weather now: `clear`, `rain`, `snow` or `thunder`

Positions are in blocks from the computer's middle, in its own frame: forward the way its front faces,
right to its own right. If the sensor's buffer filled and events were
dropped, a line `lost n` comes before the next event, as an input device's `SYN_DROPPED` does.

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
plays, and a write waits while the card's buffer (one second) is full. An open starts at OSS's
defaults (8000 samples a second, unsigned 8-bit, mono), so `cat file.raw > /dev/dsp` plays a raw
file. The card is not opened for reading. Its `ioctl`s are OSS's names:

| ioctl | Argument | Does |
|---|---|---|
| `SNDCTL_DSP_SPEED` | a rate | sets and answers the rate |
| `SNDCTL_DSP_SETFMT` | `AFMT_U8`, `AFMT_S16_LE` or `AFMT_IMA_ADPCM` | sets and answers the format |
| `SNDCTL_DSP_CHANNELS` | 1 or 2 | sets and answers the channels |
| `SNDCTL_DSP_GETODELAY` | | the bytes queued |
| `SNDCTL_DSP_RESET` | | drops what is queued |
| `SNDCTL_DSP_SYNC` | | waits until what is queued has played |

An ADPCM block's size (WAV's block align), which OSS never had, is the card's own method:
`sys.ioctl(fd, "setFormat", {block = 1024})`. [`aplay`](/programs/aplay/) plays WAV files.

## Events and polling

A device file can be polled with `sys.poll` (see [The sys library](/mcos/sys-api/)). A redstone file
is always readable and reports a change as `PRI`, as a GPIO's sysfs value does; any other device's
file reports its device's news as `PRI`. An event file is
readable while an event waits. **A file gets its device's events from the moment it's opened, never
ones from before** (as Linux's event devices do): every file open on a device gets each event that
comes after its open, and an event that came while no file was open is gone by the next open. So a
`cat` or a `tail -f` left running shows what happens, as it happens. When a program blocks on a device and nothing else has work, the
kernel sleeps the computer until the device's [interrupt](/concepts/interrupts/).
