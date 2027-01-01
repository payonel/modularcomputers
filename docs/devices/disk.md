---
title: Hard Disk
nav: Disk
section: Devices
order: 20
---

A hard disk keeps files. It comes in one of two formats: **hfs**, where the disk serves files itself,
or **raw**, where it is bytes you read and write by offset.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `storage` |
| In `/dev` | `storage0`, `storage1`... in bus order |
| Address | A SATA slot path such as `sata:0` |
| Tiers | 1 (1 MiB), 2 (4 MiB), 3 (16 MiB) |
| Queues | `actions` (how each `setMode` went; lossless), `events` (what changed on it; lossy); an open file's own, `actions` (how its `close` went; lossless) |
| Power | Each tier its own draw (a server setting: see [Settings](/settings/#power-draw)) |
| Info | `tier`, `capacity`, `mode` |

</div>

For the item and its sockets, see [Hard disk](/hardware/disk/). To format, wipe or clone one, see
[Disk Station](/devices/disk-station/).

## Formats

- **hfs** serves files. They are real files in the world save, in a folder named for the disk.
  Paths are the disk's own, from its root: `/notes/a.txt`. Nothing a program names can reach outside
  the disk, and `..` at the root stays at the root. A path is UTF-8 text, and the host's files are
  named in it (`/café.txt` is `café.txt` in the save). A path that isn't UTF-8 is refused, as are
  names a host could mistake for something else (a backslash, a colon, a NUL, a name ending in a
  space or a dot, and names like `con` or `nul`): `{why = "bad_argument", argument, value = the
  name, expected = "name"}`.
- **raw** is a block device: bytes read and written at any byte offset, from 0 to the disk's
  capacity. A raw image ends where its data does, and past it are zeros.

A disk in one format refuses the other format's methods. A file system's methods fail on a raw disk
(`{why = "denied", reason = "raw_disk", value = ""}`), and `read` and `write` by offset fail on an
hfs disk (`{why = "denied", reason = "hfs_disk", value = ""}`: format it raw to read and write it
by offset).

Space counts each file's bytes plus 512 for each file and directory, so empty files are not free.
A full disk fails a write with `{why = "limit", of = "disk", max = its capacity}`.

Every failure is a table of its why and its fields (see [Devices](/devices/)); a path a method
can't use is `bad_argument` (`expected = "path"` outside the disk), a path that isn't there
`{why = "not_found", kind = "file", value = path}`. A call that's fine but meets what's there in
the wrong state is `bad_state`, `of = "path"`, `value` the path, and `expected` the state it needs:
`absent` (it already exists), `empty` (a directory not empty), `file` (it's a directory), `link`
(it isn't a link), `not_root` (the root can't be removed), `outside_source` (a directory can't move
into itself). A handle's are `of = "handle"`: `open` (it's closed), `readable`, `writable`.

## In mcos

mcos boots from an hfs disk and mounts it at `/`. Every other hfs disk is mounted as it joins the
bus, by where it is: a disk in SATA slot 1 at `/mnt/sata/1`, a disk known only by its id at
`/mnt/id/<id>`. It is unmounted when it leaves (files open on it then fail with `EIO`). Programs use
the files there as any others (see [Filesystem](/mcos/filesystem/)). A raw disk is not mounted.

### /dev/storage0, /dev/storage1...

Each disk's file in `/dev` is the disk's bytes, as a Linux block device's are: from offset 0 to its
capacity, read, written and sought anywhere.

- **Read** gives the bytes where the file is (at most 4096 at a time), and moves on. At the
  capacity it gives nothing (the end of the file). A raw disk never written reads as zeros.
- **Write** puts the bytes where the file is, at once (no buffering on the disk's side), and moves
  on. At the capacity it fails with `ENOSPC`.
- **Seek** works from the start, from where it is, and from the end (the capacity). Past the
  capacity, a read or a write fails with `EIO`.
- An **hfs disk's** file refuses reads and writes with `EMEDIUMTYPE`: its filesystem owns its bytes.
  It can still be opened, for its ioctls.
- A disk that is only read (a Disk Station's source) refuses writes with `EROFS`.

For `sys.poll`, a disk's file is always ready to read and to write, and has `PRI` while the disk has
a change it hasn't given that file (its `read` ioctl on the `events` [queue](/concepts/queues/): below).

```sh
lsdev                   # every device, with its /dev name
label storage1 backups  # a label on the disk's item
df                      # each mounted disk's size and use
```

### Its ioctls are its methods

The file's ioctls are the disk's methods below but `open`, by name, with their arguments, in any open mode,
on either format, mounted or not. A method that answers nothing gives `true`; one that fails gives
`nil`, its why, `EINVAL` (`EIO` for a `fault`) and the failure itself (`{why = "not_found", ...}`: see
[/dev](/mcos/dev/)); a disk that is gone gives `ENODEV`.

From a program, the [devices library](/mcos/devices-library/) has the same methods:

```lua
local devices = require("devices")
local disk = assert(devices.open("storage1"))
local free = disk.getCapacity() - disk.getUsed()
```

Paths given to `list`, `stat` and the others are the disk's own, from its root, whatever it is
mounted as. `setLabel` (the kernel's, on every device file) puts a label on the disk's item.

Some methods are for code without an OS, such as an EEPROM's, and are not for programs under mcos.
`open` gives a handle that only code calling the board can use (an EEPROM's program, mcos's kernel), so
mcos doesn't offer it to programs: its ioctl answers as
for a method the disk doesn't have (`{why = "not_found", kind = "method", value = "open"}`), and
`/sys` doesn't list it (under mcos, open files through the filesystem). A mounted disk's changes come to
programs as [inotify](/mcos/sys-api/) notices, and to a file open on the disk as items of its `events`
queue, `disk.read("events")`: named, always, as a `read` with a number is the raw disk's. Through an ioctl, `stat` of a path with nothing there gives
`nil`, and so does `read` at the end of a raw disk.

## With evtest

[`evtest`](/programs/evtest/) prints each change made to the disk, by path, whoever made it, until Ctrl+C. Started
with `&`, then `echo hello > /note; mv /note /old; rm /old`:

```
$ evtest storage0 &
Device: storage0, type storage, id:9a02c3e1-...
Queues: actions (lossless), events (lossy)
Testing ... (interrupt to exit)
47 events event=create path=/note
49 events event=modify path=/note
54 events event=rename from=/note path=/old
57 events event=remove path=/old
```

Its numbers skip, as every file closed on the disk takes some. Paths are the disk's own, from its top, not where it's mounted. The fields are the ones in [Events](#events). To keep what
it prints, write it to `/tmp`, which is in memory: a file on the disk being watched is a change to that disk too.

## Methods, both formats

### getCapacity() → bytes

How many bytes the disk holds.

### getUsed() → bytes

Bytes in use. On hfs: files and their entries, and what open files will write at close. On raw: the
whole capacity.

### getMode() → "hfs" or "raw"

The disk's format.

### setMode(mode) → number

Formats the disk as `"hfs"` (an empty filesystem) or `"raw"`. Everything on it is lost and open
files close. It answers its number, and how it went is its [result](#results), in `actions`. Any other mode fails with `bad_argument` (`expected = "mode"`); a read-only disk fails with
`{why = "denied", reason = "read_only", value = ""}`.

## Methods, hfs

Every one fails on a raw disk. Writes fail with `denied`, `reason = "read_only"`, on a read-only
disk (a [Disk Station](/devices/disk-station/)'s source disk).

### open(path[, mode]) → handle

For code without an OS (not offered under mcos: see above). Opens a file. `mode` is `r` (the default), `r+`, `w`, `w+`, `a` or `a+`, as C's `fopen` (a `b` is
ignored). A new file is made at once, empty. At most 16 files are open at once on a disk
(`{why = "limit", of = "open_files", max = 16}`). Fails with `not_found` (`kind = "file"`),
`bad_state` (`expected = "file"`: a directory), or `bad_argument` (`expected = "mode"`).

The handle has its own methods, below.

### list(path[, typed]) → names

The names in a directory, sorted; directories end in `/`. With `typed` true, a table of
`{name, type}` each, where type is `file`, `directory` or `link`. `path` defaults to `/`. Fails
with `not_found` (`kind = "file"`) when it is not a directory.

### stat(path[, nofollow]) → {type, size, modified} or nil

What is at `path`, its `type` saying what it is (as `list` names it), and each type its own fields,
all always there:

| type | fields |
|---|---|
| `"file"` | `size` (its bytes), `modified` |
| `"directory"` | `size` (0), `modified` |
| `"link"` | `size` (its target's length), `target` (what it points to), `modified`: only with `nofollow` |

`modified` is the world's time when it last changed, in milliseconds (a game tick is 50). Nil if
there is nothing there. Without `nofollow`, a link at the end of `path` stops the call
(`symbolic_link`, below), as a link on the way does: the operating system follows it and asks
again, so mcos's `stat` gives what the link leads to.

### mkdir(path) → nothing

Makes a directory. Its parent must exist. Fails with `bad_state` (`expected = "absent"`).

### remove(path) → nothing

Removes a file, a link (not what it points to), or an empty directory (`bad_state`, `expected = "empty"`).
The root cannot be removed (`expected = "not_root"`).

### rename(from, to) → nothing

Moves a file or directory. `to` must not exist (`bad_state`, `expected = "absent"`, `value` `to`), and a
directory cannot move into itself (`expected = "outside_source"`).

### symlink(target, path) → nothing

Makes a symbolic link at `path`. The target is any text but an empty one or one with a NUL
(`bad_argument`, `expected = "target"`; the operating system follows it, the disk never does), at most 1023 bytes (`{why = "limit", of = "link", max = 1023}`). `path` must not exist (`bad_state`, `expected = "absent"`). A link is kept as a CIFS
`XSym` file of 1067 bytes.

### readlink(path) → target

A link's target. Fails with `bad_state` (`expected = "link"`).

A path that meets a link on the way (or at its end, for a call that follows links) stops there:
`{why = "symbolic_link", at, target}`, `at` the link's path on the disk and `target` its text. The
disk never follows a link itself (its target can be anywhere in the operating system's tree, which
the disk can't see): the operating system goes on from there, as an SMB2 server stops on a link and
its client follows it.

## Methods, raw

Every one fails on an hfs disk.

### read(offset, n) → string or nil

Up to `n` bytes (at most 4096) from the byte offset, fewer at the end. Nil at the end. An offset
past the capacity fails with `{why = "not_found", kind = "offset", value = offset}`, a negative `n`
with `bad_argument` (`expected = "count"`).

### write(offset, data) → count

Writes the bytes at the offset, as many as fit before the end, and gives how many it wrote. Fails
with `denied` (`reason = "read_only"`) on a read-only disk.

## File handles

A handle never holds a host file open. It reads through a 4096 byte window, and buffers its writes.
`close` commits them all at once: the file is all old or all new. Power lost, or the disk taken out,
before `close` loses the writes. Under mcos, `sys.close` and `io`'s `close` wait until that's done, and say
why when it wasn't (`EIO`). A handle left unclosed and forgotten is abandoned the same way.
Writes reserve space as they go and fail with `{why = "limit", of = "disk", max}` when there is none.

### handle.read(n) → string or nil

Up to `n` bytes (at most 4096), nil at the end. Fails with `bad_state` (`of = "handle"`, `expected = "readable"`). A reader at the
end looks again for data another handle has added since.

### handle.write(data) → nothing

Writes where the file is at (at the end, if opened to append). Takes effect at close. Fails with
`bad_state` (`of = "handle"`, `expected = "writable"`), or `{why = "limit", of = "memory", max}` when the program's memory cannot
hold it (`max`: the RAM installed).

### handle.seek([whence[, offset]]) → position

Moves to `offset` from `"set"` (the start), `"cur"` (the default) or `"end"`, and gives where it is.
Fails with `bad_argument`: `expected = "whence"`, or `argument = 2`, `expected = "offset"` before the start.

### handle.close() → number

Commits what was written and closes. It answers its number, and how it went is its result, in the handle's
own `actions` queue: `{seq, event = "close", action, ok = true}`, `action` the number. Once that's read, the
handle is gone. A close that couldn't write has `ok = false`, why (a `fault` with `condition =
"io_error"`; or `limit`, `of = "disk"`), and its `call`; the handle stays open with its writes kept, and can be
closed again. At the board:

<!-- lua-fragment -->
```lua
local _, number = board.invoke(file, "close")
board.waitForInterrupt(nil, {file, "actions"})
local _, done = board.read(file, "actions")  -- done.action == number
```

## Results

What works on the whole disk, or writes a whole file, is an [action](/concepts/interrupts/): its call
answers a number at once, and its result says how it went. `setMode`'s is in the disk's `actions` queue,
`{seq, event = "setMode", action, ok = true}`; one that couldn't has `ok = false`, a fault's fields (`why =
"fault"`, `condition = "io_error"`, `part`, `message`) and its `call`. What a method can't do at all it refuses at
the call, with no result. Every other method has its answer at once, and no result.

### sync() → boolean

Whether no action of the disk's is under way. It never waits. How its actions went is in their results.

## Events

A disk reports every change made on it, whoever made it (this computer, another one, a Disk
Station), in its `events` [queue](/concepts/queues/): `board.read(disk, "events")`. It's lossy: when
it's full the oldest goes, and the next one read says how many did, `lost`. Reports are kept
across a save, and dropped when no program runs.

| Event | Fields |
|---|---|
| `modify`, `create`, `remove` | `path` |
| `rename` | `path` (the new one), `from` |
| `format` | `path` (`/`), `mode`: formatted, or replaced whole (a Disk Station's clone) |
| `write` (raw) | `offset`, `length`: its `write` method's |

Under mcos, the kernel reads a mounted disk's
reports and gives them to programs as inotify notices, in the paths it is mounted at
(`MODIFY /mnt/sata/1/log`, a rename as `MOVED_FROM` and `MOVED_TO`, a format as `OVERFLOW`).

## Examples

### Back up a directory onto another disk

Copies `/home` onto the disk in SATA slot 1, keeping the last three copies, after asking the disk
whether the copy fits.

```lua
{% include disk-backup.lua %}
```
[Download disk-backup.lua](/examples/disk-backup.lua)

### Keep a log on a raw disk

A raw disk has no files: this program keeps its own format on the disk's bytes, through its `/dev`
file, read and sought by offset.

```lua
{% include disk-raw-log.lua %}
```
[Download disk-raw-log.lua](/examples/disk-raw-log.lua)

```sh
dmesg | lua disk-raw-log.lua add
lua disk-raw-log.lua show
```

### Watch a disk for changes

Logs every change made on a mounted disk, by anyone, as it happens.

```lua
{% include disk-watch.lua %}
```
[Download disk-watch.lua](/examples/disk-watch.lua)

### Survey every disk

Asks each disk on the bus for its format, its use and what is at its root, whether mcos mounted it
or not.

```lua
{% include disk-survey.lua %}
```
[Download disk-survey.lua](/examples/disk-survey.lua)
