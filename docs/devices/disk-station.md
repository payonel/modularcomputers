---
title: Disk Station
section: Devices
order: 30
---

A Disk Station is a dock for disks. It formats, wipes, clones and installs mcos on a disk without
crafting it alone. Each action is a method, a line written to its file, and a switch in its screen.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `disk_station` |
| In `/dev` | `diskstation0`, `diskstation1`... in bus order |
| Address | Cabled: it is known by its `id:` name |
| Queues | `actions` (how each action went; lossless) |
| Power | A little at rest (a server setting: see [Settings](/settings/#power-draw)); each action costs power (a server setting: see [Settings](/settings/#power-cost)), paid from the bus's power while a running computer supplies it, else from the station's battery |
| Info | none beyond the common ones |

</div>

For the block and its slots, see [Disk Station](/hardware/disk-station/).

## Target and source

The station works on its **target** disk. Its **source** disk is optional and only read, as a
forensic dock's write blocker is: every write to it fails with `denied` (`reason = "read_only"`). The source is used
by `clone`.

Both disks, and the station itself, are on the bus of the computers wired to it, beside each other.
A disk behind the station is on the bus only while the station is. See [Bus](/concepts/bus/). Once
on the bus, each disk is a normal [hard disk](/devices/disk/), with its own `/dev/storage` file.

## In mcos

### /dev/diskstation0

The station's file is text, as a sysfs attribute is.

- **Read** gives a line a slot, the target first:

  ```
  target 2 hfs 40960 4194304 backups
  source -
  ```

  For a disk the line is: the slot, its tier, its format, bytes used, capacity, and its label (a
  disk with no label ends after its capacity). An empty slot is `slot -`. The file holds the slots
  as they were when it was first read; seek back to the start to read them afresh.
- **Write**: each line written is an action: `format`, `wipe`, `clone`, `install` or
  `update`. Any other line fails the write with `EINVAL`. An action the station refuses fails it too:
  with `EIO` for a `fault` (no disk, no power), with `EINVAL` for a `limit` (`of = "disk"`: the source too big for the target). Through `io`, a write is buffered: the line goes when the
  file is flushed or closed, and that call reports the failure.
- For `sys.poll`, the file is always ready to read and to write, and has `PRI` while an action's
  [result](#results) waits for it.

```sh
cat /dev/diskstation0
echo install > /dev/diskstation0
```

### Its ioctls are its methods

The file's ioctls are the methods below, by name, in any open mode. They say why an action was
refused, as a write cannot: the ioctl gives `nil`, its why (`fault`, `limit`), `EINVAL` (`EIO` for a `fault`) and the failure
(`{why = "fault", condition = "missing", part = "power", message = "power required"}`). An action that was taken gives its number.

From a program, the [devices library](/mcos/devices-library/) has the same methods:

```lua
local devices = require("devices")
local station = assert(devices.open("diskstation0"))
local number, why = station.install()     -- refused: nil and why
if number then
  local done = station.read("actions")    -- how it went
  print(done.event, done.ok)
end
```

## With evtest

[`evtest`](/programs/evtest/) prints the result of each action a program gives it, until Ctrl+C. Started with
`&`, then `echo install > /dev/diskstation0`:

```
$ evtest diskstation0 &
Device: diskstation0, type disk_station, id:5d17f0aa-...
Queues: actions (lossless)
Testing ... (interrupt to exit)
2 actions event=install action=1 ok=true
```

A switch pressed in its window is an action as any, with a number and a result there. `cat /dev/diskstation0` says what's in it now. The disks in it are devices of their own, and `evtest` watches
each: a format or a clone is an event of the [disk](/devices/disk/#with-evtest).

## Methods

Each action answers its number at once, and how it went is its [result](#results). What can't be done is
refused at the call, with no result.

Every action is refused with a fault, `condition = "missing"`, when it can't be done: `part = "destination"`
(`message = "storage disk target required"`) when the target slot is empty, and `part = "power"` when
neither the bus nor the battery can pay for it. A line written that isn't an action fails the write
with `EINVAL`. An action refused costs nothing; any other is paid for in full before it starts, so one that
fails part way stays paid.

### format() → number

Puts an empty hfs filesystem on the target. Everything on it is gone.

### wipe() → number

Makes the target raw, with no filesystem. Everything on it is gone.

### clone() → number

Makes the target a copy of the source: its format and its contents, with the files' times kept.
Fails with a fault, `condition = "missing"`, `part = "source"` (`message = "source disk required"`),
when the source slot is empty, and with
`{why = "limit", of = "disk", max = the target's capacity}` when what is on
the source is larger than the target: an hfs source's used bytes, or a raw source's whole capacity
(a raw source needs a target as big). The target is unchanged when it is refused.

### install() → number

Formats the target as hfs, then copies mcos onto it (the mod's latest).

### update() → number

Writes the mod's latest mcos files over the target's, `/etc` too. Everything else on the disk is
left, and `/home` is never written over. The target must be hfs (a raw one fails with
`{why = "denied", reason = "raw_disk", value = ""}`).

### get() → {target = disk, source = disk}

The state of the slots. A disk is `{tier, mode, used, capacity, label}`; `label` is `""` when
the disk has none, and an empty slot is left out of the table.

### sync() → boolean

Whether no action of its own is under way. It never waits. How its actions went is in their results.

## Results

| Queue | Item |
|---|---|
| `actions` | `{seq, event, action, ok = true}`: `event` the method, `action` the number its call gave |

One that failed part way has `ok = false`, a fault (`why = "fault"`, `condition = "io_error"`, `part =
"storage"`, `message`) and its `call`.

The station has no events of its own. Changes to the disks are reported by the disks themselves
([Hard disk](/devices/disk/)), so a program that watches a disk sees the work.

## Examples

### Do one action, checking first

Through the station's file: reads the slots, checks the action can be done, writes it, and reads
the slots again.

```lua
{% include disk-station-do.lua %}
```
[Download disk-station-do.lua](/examples/disk-station-do.lua)

```sh
lua disk-station-do.lua install
```

### Clone a disk

Through the station's methods, which say why when they refuse, and its `actions` queue, which says how the
clone went.

```lua
{% include disk-station-clone.lua %}
```
[Download disk-station-clone.lua](/examples/disk-station-clone.lua)

### A duplicator

Left running, it makes each disk put in the target slot a copy of the source, or a fresh mcos
install when there is no source, and logs each one.

```lua
{% include disk-station-duplicator.lua %}
```
[Download disk-station-duplicator.lua](/examples/disk-station-duplicator.lua)
