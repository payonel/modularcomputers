---
title: Programming with sys
section: mcos
order: 72
---

`sys` is how a program asks the kernel for something: the table of mcos's system calls, which are Linux's. This
guide teaches it from the start, with whole programs. [The sys library](/mcos/sys-api/) is the reference, every call
one by one.

**You may not need it.** `sys` is programming close to the kernel, as calling `read(2)` and `poll(2)` from C is. Most
programs here never do:

| You want to | Use |
|---|---|
| work a device: a robot, a redstone card, a sensor | [`devices`](/mcos/devices-library/) |
| read and write files, the screen, the keyboard | `io`, `print` |
| run a command | `os.execute`, `io.popen` |
| fetch a page | [`http`](/mcos/sys-api/#http) |
| do two things at once | [`thread`](/mcos/threads/) |
| wait for several things in one place, run processes joined by pipes, talk over a network, catch Ctrl+C | `sys` |

All of those are written with `sys`, and wait because it does. They mix freely with it in one program.

## The whole thing in one page

```lua
local sys = require("sys")
```

- **A file is a number.** `sys.open` answers a *descriptor*, and every other call takes it. A device, a pipe, a
  terminal and a network connection are files too, so the same few calls work on all of them.
- **0, 1 and 2 are open already:** what the program reads (standard input), what it writes (standard output), and where its
  errors go.
- **A call that fails answers `nil`, words, and the errno**, a string: `nil, "No such file or directory", "ENOENT"`. So
  `assert(sys.open(path))` stops the program with the words, and `errno == "ENOENT"` is how to tell one failure from another.
- **A call waits until it's done.** `sys.read` on the keyboard returns when there's a line. Only its thread waits: other programs
  run on, and so do this one's other threads. There's nothing to yield and no events to pull.
- **What's open closes by itself as the program ends**, however it ends.

## Reading and writing

```lua
{% include sys-copy.lua %}
```
[Download sys-copy.lua](/examples/sys-copy.lua)

```
$ lua /home/sys-copy.lua /etc/profile /home/profile
412 bytes
$ lua /home/sys-copy.lua /nope /home/x
sys-copy: No such file or directory (ENOENT)
```

- `sys.read(fd)` gives **what there is**, up to 4096 bytes, as `read(2)` does, and `""` at the end. So a file is read in a
  loop. (`io`'s `file:read("a")` is that loop.)
- `sys.write(fd, data)` writes all of it, waiting for room if it must, and answers how many bytes.
- A disk's file has what's written once it's **closed**: that close waits until the disk has it, and is the call
  that says so if it couldn't. So check it. Two programs looking at one file see it change all at once.

`sys.lseek` moves about in a file, `sys.stat` says what one is, `sys.getdents` lists a directory; `fs`
([its library](/mcos/sys-api/#fs)) has the friendlier forms.

## Devices

A device is a file in `/dev`, and what it can do are the file's *ioctls*: its [methods](/devices/), by name.

```lua
local sys = require("sys")
local robot = assert(sys.open("/dev/robotics0"))
local number = assert(sys.ioctl(robot, "walk", 3))        -- its walk method: waits its turn, and begins
local done = assert(sys.ioctl(robot, "next", "actions"))  -- waits for how it went
if not done.ok then
  print("stopped: " .. done.why)
end
```

- **Arguments and answers are Lua's own values**, tables too: `sys.ioctl(card, "set", {north = {powered = 15}})`.
- **A command waits its turn, not its end.** `walk` answers as soon as the robot has begun. Until then, the robot may have been
  finishing something else, and the call waited. How the walk went is an *item*, later, in the robot's `actions` queue.
- **`next` takes the next item** of a [queue](/concepts/queues/), and waits for one. It's the kernel's own ioctl, beside the
  device's. So is `subscribe`, which says which queues you want.
- **A failure has a fourth answer**, the device's own table: `nil, "fault", "EIO", {why = "fault", condition =
  "missing", part = "legs", message = "legs required"}`.

`devices.open("robotics0").walk(3)` is that `sys.ioctl`, and nothing more: that's why the library is the one to
use. Most devices have no bytes, so `sys.read` and `sys.write` on them fail with `EINVAL`; a terminal, a raw disk, the EEPROM and
the sound card have them. [/dev and /sys](/mcos/dev/) has every kind of device's file.

## Programs joined by a pipe

`sys.spawn` starts a program as a process of its own; `sys.pipe` makes a pipe, and the child is given one end of it.

```lua
{% include sys-pipe.lua %}
```
[Download sys-pipe.lua](/examples/sys-pipe.lua)

```
$ lua /home/sys-pipe.lua ls /bin
52 lines, exited 0
```

- The child has the files it's given, and only those: `{[1] = writer}` makes its output the pipe. Its others, 0 and 2, are this program's.
- **Close your own copy of the writing end.** A pipe ends when *nobody* has it open to write. Forget it, and the
  last read waits for ever, for yourself.
- A pipe holds 4 KiB. A writer waits for room and a reader for data, so neither needs to know how fast the other is.
- `sys.waitpid` gives the child's end: `"exited"` and its status, or `"killed"` and the signal. An ended child stays
  in `ps` until somebody has asked.

(`io.popen("ls /bin")` is all of this in a line.)

## Waiting for several things

One call waits for one thing. `sys.poll` waits for many, and says which are ready:

```lua
{% include sys-either.lua %}
```
[Download sys-either.lua](/examples/sys-either.lua)

You give it a table: each descriptor, and what you want to know of it. It answers the same way, with those that are
ready, or an empty table when the time ran out.

| Ask for | Ready means |
|---|---|
| `IN` | a read won't wait: a line typed, bytes in a pipe or a connection, somebody to `accept` |
| `OUT` | a write won't wait; of a device, that it can take a command |
| `PRI` | a device has an item for you: `next` won't wait. Add `queues = {"actions"}` to mean only those |
| `HUP`, `ERR` | the other end, or the device, is gone; it's broken. These come unasked |

- **Polling takes nothing.** What it found is there for the call that follows.
- **Take what it tells you about.** Something left there makes the next poll return at once, and the program spins. That's what
  `subscribe` is for above: a file given only `events` can't be woken by results nobody takes.
- With no time it waits as long as it takes; with `0` it only looks.

Two threads, each waiting for one thing, are often simpler. Poll when one place must decide.

## When you can't wait

Sometimes a program has work to do and only looks in on something now and then. Then tell the file not to wait:

```lua
{% include sys-busy.lua %}
```
[Download sys-busy.lua](/examples/sys-busy.lua)

`O_NONBLOCK` is a setting of the open file, off when it's opened, as on Linux. Give it to `sys.open`, or switch it later:

```lua
local sys = require("sys")
local fd = assert(sys.open("/dev/robotics0"))
sys.fcntl(fd, "F_SETFL", {O_NONBLOCK = true})   -- on
print(sys.fcntl(fd, "F_GETFL").O_NONBLOCK)      -- true
sys.fcntl(fd, "F_SETFL", {})                    -- off: what isn't named is
```

With it, a call that would have waited fails at once, and the errno says so:

| Call | What you get |
|---|---|
| `read`, `accept`, `recvfrom`, the ioctls `next` and `sync` | `EAGAIN`: nothing yet |
| `write` | it writes what fits and answers how much; `EAGAIN` when nothing does |
| an ioctl that's a command | `EBUSY`: the device can't take it yet, and the fourth answer says what it's busy with |
| `connect` | `EINPROGRESS`: it goes on by itself |

`sys.poll` says when it's worth asking again. Three things to know:

- **Asking in a tight loop is a mistake**: the computer runs flat out to hear "nothing yet". Do real work between two looks, as this program
  does, or `poll`.
- **The setting is the open file's, and shared by whoever shares it.** Your standard input is also the shell's: set *that*, and the
  shell has it too. That's why the program above opens `/dev/tty` for itself.
- **It's rarely needed.** A file that waits, with `sys.poll` before it, does nearly everything.

## Signals

Ctrl+C sends `SIGINT` to the program in front, and `kill` sends `SIGTERM`. Either ends it, unless it has a *handler*:

```lua
{% include sys-tidy.lua %}
```
[Download sys-tidy.lua](/examples/sys-tidy.lua)

- A handler runs as the signal comes, whatever the program was doing, then the program goes on from there. A call that was
  waiting ends with `EINTR`.
- **Keep it small.** Set a variable, and let the program's own loop act on it. An error in a handler ends the program.
- `SIGKILL` (`kill -9`) can't be caught. Files still close.
- `"ignore"` in place of a function makes a signal do nothing; `"default"` puts it back.

## Networks

A socket is a file whose other end is another computer. Between computers in the world, over [network cards](/devices/network-card/),
and out to [the internet](/devices/internet-card/), the calls are the same; only `sys.socket`'s second argument differs.

```lua
{% include internet-web.lua %}
```
[Download internet-web.lua](/examples/internet-web.lua)

- **A server:** `socket`, `bind` to a port, `listen`, then `accept` in a loop. Each `accept` waits for a visitor and gives a *new*
  descriptor, that visitor's.
- **A client:** `socket`, `connect`, then `read` and `write`.
- A connection is a stream: one `write` may come as two `read`s. So a program reads until it has what it was waiting for, here an
  empty line.
- A thread a visitor is the simple shape, since each only waits for its own.

Whether computers may listen at all, and on which ports, is the Minecraft server's to say
([Settings](/settings/#internet)): they can't, unless its operator allows it.

Datagrams are single messages with no connection: each `sendto` says where, each `recvfrom` says from whom, and one may be lost. So a
program that asks a question waits a while, and asks again:

```lua
{% include internet-udp.lua %}
```
[Download internet-udp.lua](/examples/internet-udp.lua)

[Networking](/mcos/networking/) has all the rules.

## Common mistakes

| What you see | Why |
|---|---|
| `Bad file descriptor` (`EBADF`) | the file was opened only to read and is being written, or the other way round; or it's closed |
| `Invalid argument` (`EINVAL`) from `sys.read` on a device | it has no bytes: use its [ioctls](/mcos/dev/#three-things-to-do-with-a-devices-file) |
| `Too many open files` (`EMFILE`) | 64 are open: one is opened in a loop and never closed |
| a device stops taking commands, for everybody | a file is open on it, subscribed to its `actions`, and [nobody takes them](/concepts/queues/#take-what-your-file-is-given-or-hold-others-up) |
| a read on a pipe never ends | this program still has its writing end open |
| what was written isn't in the file | it isn't closed yet |
| `sys.poll` returns at once, every time | something it reported was left there |

## How it works underneath

[How system calls are built](/os/syscalls/) makes a small kernel with calls like these, and shows what mcos's does when your program
calls `sys.read`.
