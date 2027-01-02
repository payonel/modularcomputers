---
title: How system calls are built
nav: System calls
section: Your own OS
order: 5
---

An OS that runs several programs at once stands between them and the hardware. This page builds a
small one, a real kernel in about 300 lines: programs side by side, system calls that wait, devices
as files. Then it walks through [mcos](/mcos/)'s own kernel, which is made of the same parts, and shows how
each of its `sys` calls comes down to what the [board](/devices/#from-the-eeprom-the-board-api) offers.

## The idea

The board never waits. A method answers at once, a [queue](/concepts/queues/) with nothing in it reads as
`nil`, and a robot given a second walk says `busy`. That's right for hardware, and awkward for programs: nobody wants
to write a loop round every read.

So an OS adds one thing, in one place: **waiting**. A program makes a *system call* and stops. The
kernel does the device's part, and if the answer isn't there yet, it leaves that program stopped, runs the
others, and asks again once the device has news. To the program, the call took a while. To the computer,
nothing ever waited but one call, `board.waitForInterrupt`, when nobody had anything to do.

Each layer does one job:

| Layer | Its job | Waits? |
|---|---|---|
| The device | does what it's told, puts what it has to say in its queues | never |
| `board` | reaches a device: `invoke`, `read`, `queues` | never, but for `waitForInterrupt` |
| A driver, in the kernel | makes a device a file: turns `read` and `ioctl` into `board` calls, and "not yet" into "ask me again" | never: it says what to wait for |
| The kernel's `sys` | stops a program till its answer is there | the program does, unless its file is set not to |
| A library (`io`, `devices`) | makes the calls pleasant | as `sys` does |

## What you need

- [ ] Your OS disk from [Booting your own code](/os/boot/), and its boot entry.
- [ ] A [redstone card](/devices/redstone-card/) in the computer, and a redstone lamp on the case's north side.

## The whole thing

`/init.lua`, the kernel:

```lua
{% include os-kernel.lua %}
```

[Download os-kernel.lua](/examples/os-kernel.lua)

`/main.lua`, the first program it runs:

```lua
{% include os-kernel-main.lua %}
```

`/blink.lua`, the program that one starts:

```lua
{% include os-kernel-blink.lua %}
```

Put all three on your OS disk, boot it, and type while the lamp blinks:

```
Type something. Type off to end.
> hello
you typed: hello
> off
```

The computer turns off once both programs have ended.

## Step by step

### 1. A process is a coroutine the board can stop

```lua
p.co = coroutine.create(program)
board.addstop(p.co)
```

A plain coroutine runs until it yields, so one that never did would keep the computer. `board.addstop` names a
coroutine as a *stop*: whoever resumed it gets control back whenever something inside it traps (the next
step), and whenever its slice of time is spent. The program is *frozen*
where it is, between two instructions. It didn't yield, and can't tell. `debug.isfrozen(co)` says a
coroutine was stopped so, and `debug.thaw(co)` goes on with it.

That's all `run` does: resume the program the first time, thaw it every time after. Try a program that's only
`while true do end`, and the lamp goes on blinking beside it.

### 2. A system call is a note and a trap

```lua
sys[name] = function(...)
  local me = running
  me.request = table.pack(name, ...)
  board.trap()
  return table.unpack(me.reply, 1, me.reply.n)
end
```

A program can't call the kernel: it has no `board`, and nothing of the kernel's but this table. So it
writes down what it wants, and executes `board.trap()`, as a program on a real CPU loads its registers and executes
the `syscall` instruction. The trap stops the process; `run`, which was resuming it, goes on; it finds the
request, and `serve` calls the kernel's own function for it. The reply is left in the process's table. When the
process is thawed, `board.trap()` returns, and so does the call.

The kernel's function runs on the kernel's own coroutine, never on the program's.

### 3. An open file is a table of functions

`sys.open` finds a driver for the path and gets a table from it: `read`, `write`, `ioctl`, `close`, whichever make
sense. The program gets only a number, its place in the process's list. So `read`, `write` and `ioctl` are the same few lines
for every kind of file, and a new kind is a new driver and nothing else. This kernel has three: the console, the boot
disk's files, and one for every other device.

### 4. The device driver: a method is an ioctl

This is where the board is called. An ioctl named for a method *is* that method:

```lua
local answer = table.pack(board.invoke(id, method, ...))
```

Three things can come back:

- **It answers.** So does the ioctl.
- **It refuses for good** (`bad_argument`, `fault`...). The ioctl fails, saying why.
- **It refuses for now:** `{why = "busy", id, queue}`. The refusal names the queue that has news when the
  device is free, so the driver looks there. If something came already, it tries again; if not, it
  answers `BLOCK` and adds that queue to what the kernel is listening to.

`next` isn't a method of the device's. It's the kernel's own ioctl, over `board.read`: the next item of a queue, or `BLOCK` and
listen. That's how a program hears how its `set` went.

The driver empties a queue before it listens to it. Interrupts are *level-triggered*: a queue with
something left in it would end every wait at once, and the computer would spin.

### 5. Waiting happens once

`BLOCK` means "not yet": `serve` leaves the process as it is, its request kept, and the loop goes on to the
others. Each pass asks every blocked process's request again, from the start. That's why a system call
here must be safe to ask twice: `sleep` works out its end once and keeps it, and an ioctl that was refused did nothing.

When a whole pass runs nobody, everybody is waiting, and only then does the computer sleep:

```lua
board.waitForInterrupt(seconds, "console", table.unpack(listening))
```

One wait, for everything any process waits for, and no longer than the soonest sleeper's time. A program
blocked on a lamp, one on the keyboard and one asleep are all in that one call.

### 6. Not waiting is the file's setting

A program that has something better to do than wait says so, of the file:

<!-- lua-fragment -->
```lua
sys.fcntl(card, "F_SETFL", {O_NONBLOCK = true})
local item, why = sys.ioctl(card, "next", "events") -- nil, "EAGAIN": nothing yet
```

It's one `if`, in one place: an answer of `BLOCK` on such a file becomes a failure. No driver knows of it.
Waiting is the kernel's, so the kernel can leave it out.

## How mcos does it

mcos's kernel is `/init.lua` on any mcos disk, and its drivers are in `/lib/modules`. `less /init.lua` shows it all. Each part above is there:

| Here | In mcos | What it adds |
|---|---|---|
| `sys[name] = function...` | `systable` | each call's function is made the first time a program uses it, so the rest cost no memory; each [thread](/mcos/threads/) has a request of its own |
| `serve` | `serve` | an error in a call is logged as a kernel bug, and the program gets `EINVAL` |
| `BLOCK`, `listen` | `k.BLOCK`, `k.listen` | `k.soon`, for what nothing will announce: asked again at the next tick |
| `run` | `run` | signals: a handler is a coroutine put in front of its thread |
| `console.pump` | `interrupt`, over a [`board.ring`](/devices/#for-an-os-that-runs-several-programs) | a key stops whatever program is running, so Ctrl+C works on a busy one |
| the loop | the loop at the end | [`board.expired()`](#whose-turn-it-is), and services the disks and cards as they come and go |
| `waitForInterrupt(...)` | `idle` | |
| `p.files` | `p.fds` | shared, with a count, after `dup` and `spawn`; the last close closes |
| the `file` tables | *descriptions* | `events` (for `sys.poll`), `seek`, `flush` |
| `devicefile` | `devfs.lua` | every reader of a device is given every item; no result is ever lost |
| `diskfile` | `hfs.lua`, under `vfs.lua` | writing, directories, links, mounts |
| `console` | `tty.lua` | the line discipline: editing, Ctrl+C, raw mode, pseudo-terminals |
| | `net.lua`, `inet.lua` | [sockets](/mcos/networking/), over the network cards and the internet card |
| | `sysfs.lua` | [`/sys`](/mcos/dev/#sys-the-devices-as-text): a device's state and methods as small text files |

Only the drivers call a device. Nothing else in the kernel does, and no program can.

### A call's life: reading the keyboard

`io.read()` in a program is `sys.read(0)` underneath.

1. `systable`'s function leaves `{"read", 0}` in the thread's `request` and traps.
2. `run` finds its coroutine frozen with a request; `serve` calls `syscalls.read`.
3. `syscalls.read` finds descriptor 0's description, the console's, and calls its `read`. No line
   is ready, so that's `k.BLOCK`.
4. Is the file set `O_NONBLOCK`? Then the call fails with `EAGAIN`, now. It isn't, so the thread is blocked.
5. Every other program is run. With nothing left to run, `idle` calls `board.waitForInterrupt`, the console among its sources.
6. A key. The wait returns, and `interrupt` takes the bytes the board left in its ring and gives them to the tty, which echoes
   them (`board.invoke(terminal, "write", ...)`) and edits the line.
7. At Enter a line is ready. The next pass asks `syscalls.read` again, and this time it's answered.

### A call's life: telling a robot to walk

`robot.walk(3)`, from the [devices library](/mcos/devices-library/):

| Layer | What happens |
|---|---|
| `devices` | `robot.walk(3)` is `sys.ioctl(fd, "walk", 3)`, nothing more |
| `sys` | the request `{"ioctl", fd, "walk", 3}`, a trap |
| the file (`devfs.lua`) | `board.invoke(id, "walk", 3)` |
| the board | the robot is turning: `false, {why = "busy", id, queue = "actions"}` |
| the file | empties that queue into its readers' files, listens to it, answers `k.BLOCK` |
| the kernel | runs the others, or idles on that queue |
| the device | the turn ends: its result goes into `actions`, and the interrupt is up |
| the file, asked again | `board.invoke(id, "walk", 3)`: `true, 42` |
| `sys` | the program is thawed: `42`, the action's number |

The walk has *begun*. How it went is an item, later, in `actions`: `next` is another
ioctl, waiting on the same queue the same way (`robot.wait(sid)` is that, until the item is number 42's).

With `O_NONBLOCK` the refusal reaches the program, as `EBUSY` and the board's own table.

### A call's life: a connection to the internet

The card answers `connect` at once with a *handle*, and says later, in the handle's own `actions`, whether it's open. `sys.connect`
makes one call of the two:

1. `board.invoke(card, "connect", "example.com", 80, false)` gives the handle's id.
2. Its `actions` is empty: listen to it, and `k.BLOCK`.
3. Asked again, the result is there: `true`, or the failure as an errno (`ECONNREFUSED`).

On a socket set `O_NONBLOCK` step 2 is `EINPROGRESS`: the connection goes on by itself, `sys.poll`'s `OUT` says when it's
done, and calling `sys.connect` again says how it went. As on Linux.

### Whose turn it is

The kernel above ends a program's turn at each system call. mcos, as Linux, lets it go on: a program writing ten
lines writes them in one turn. That needs one question. The timer that spends a program's slice may go off while the kernel is
serving it, where it stops nothing, so a program making one call after another could keep the computer for good. `board.expired()` says
whether a slice has run out since it was last asked; mcos asks at each call's end, and if it has,
the next program runs.

### What it costs

A trap costs no game time, and neither does a read the firmware already has the answer to. A method is a call
to the device, which the server makes. So a kernel keeps what it was told rather than ask twice: mcos reads the bus's list once,
and again only when the `"bus"` queue says something came or went.

## Where to go from here

- **Files you can write.** `writefile` in [your shell](/os/shell/) has the calls: a close is an *action*, so a driver's `close` blocks on its result.
- **Arguments a program made up.** Your kernel reads them on its own coroutine, so a table with a
  metamethod runs the program's code inside the kernel. mcos copies a table before it looks (`fromuser`).
- **Lua's own tables.** Here every program is given the same `string` table, so one that changes it changes it for all,
  the kernel too. mcos gives each process its own copies.
- **Poll.** Give each file an `events` function, and a call that asks several files at once is a page of code.

The [sys guide](/mcos/sys-guide/) is the other side of this page: writing programs on mcos's calls. Next:
[How data reaches a running program](/os/inbox/), or back to [Your own OS](/os/).
