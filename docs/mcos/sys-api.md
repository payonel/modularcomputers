---
title: The sys library
section: mcos
order: 70
---

`sys` is mcos's system calls, Linux's: how a program asks the kernel for anything. This page is the reference, a call at a
time. [Programming with sys](/mcos/sys-guide/) teaches it, with whole programs, and says when to use something simpler:
most programs need only the [devices library](/mcos/devices-library/) and `io`.

```lua
local sys = require("sys")
```

## Conventions

- **Errors are Lua's convention**, as `io.open`'s are: a call that fails returns `nil`, a message (what
  `strerror` would say) and the errno, which is a **string**, its Linux name (`"ENOENT"`), never a number.
  A device file's ioctls have [a table of theirs](/mcos/dev/#an-ioctls-errnos).
  ```lua
  local fd, why, errno = sys.open("/nope")
  -- nil   No such file or directory   ENOENT
  if errno == "ENOENT" then print("it isn't there") end
  ```
- **A call may wait.** A read with nothing typed, a write to a full pipe, `accept` with no connection,
  `waitpid` for a child that is still running: the process is blocked until the call can finish, and
  other processes run meanwhile. There is nothing to yield; the kernel stops and resumes the process
  ([how](/os/syscalls/)). On a file set [`O_NONBLOCK`](#sysfcntlfd-command-flags) the call fails at once instead.
- **Files are descriptors.** `open` returns a small integer, `0`, `1` and `2` are standard input,
  output and error. A process may hold 64 (Linux usually allows 1024; each open file takes some of
  the computer's RAM).
- **Paths** are relative to the process's working directory, or absolute.
- `sys` makes each wrapper the first time a program uses it, so a call you never make costs nothing.

`sys.SIGNALS` is a table of signal numbers: `SIGHUP` 1, `SIGINT` 2, `SIGKILL` 9, `SIGSEGV` 11,
`SIGPIPE` 13, `SIGTERM` 15, `SIGCHLD` 17, `SIGWINCH` 28.

Most programs use `io` (Lua's, over these calls) for files and `sys` for everything else; the page
for [the shell](/mcos/shell/) and the [programs](/programs/) are examples. `sys.fileno(file)` gives
an `io` file's descriptor, for `sys.poll`.

## Files

### sys.open(path[, mode[, flags]]) → fd
Opens a file. `mode` is `fopen`'s: `"r"` (the default), `"w"`, `"a"`, `"r+"`, `"w+"`, `"a+"`; `b` is
ignored. A directory can be opened only to read, then `getdents` lists it. A file opened only to read
has no write; only to write, no read: the other call fails with `EBADF`. `flags` is a table, `{O_NONBLOCK = true}`:
the file's [flags](#sysfcntlfd-command-flags).

### sys.fcntl(fd, command[, flags])
An open file's flags: `sys.fcntl(fd, "F_GETFL")` gives them, `{O_NONBLOCK = false}`, and `sys.fcntl(fd, "F_SETFL", {O_NONBLOCK =
true})` sets them (one not named is off; one there isn't is `EINVAL`). There's one, `O_NONBLOCK`: a call on this file that would
wait fails at once, with `EAGAIN` (a device's command `EBUSY`, a `connect` `EINPROGRESS`), and a `write` writes what fits. They belong to the
open file, so copies of its descriptor share them, a child's too. On a disk's file it changes nothing, as on Linux.

### sys.close(fd) → true
Closes a descriptor. A file's writes reach the disk when the last descriptor to it closes: that close waits
until they have, and fails with `EIO` when they can't (the descriptor is closed all the same).

### sys.read(fd[, n]) → data
Reads up to `n` bytes (4096 by default; at most 4096 for a disk's file), what's there now, like `read(2)`.
An empty string is the end of the file. On a terminal, in canonical mode, it waits for a line.

### sys.write(fd, data) → count
Writes all of `data` (a string or a number), waiting for room as long as it takes. Returns how many
bytes were written: all, or on a file set `O_NONBLOCK`, what there was room for. A write to a pipe nobody reads fails with `EPIPE` and sends `SIGPIPE`.

### sys.lseek(fd, offset, whence) → position
Moves in a file. `whence` is `"set"` (the default), `"cur"` or `"end"`. Pipes and terminals fail with
`ESPIPE`.

### sys.dup(fd[, from]) → fd
A copy of a descriptor: the lowest free one, at or above `from` if given.

### sys.getdents(fd) → entries
The entries of an open directory, `{name, type}` each, where type is `"file"`, `"directory"`,
`"link"` or `"device"`. Once.

### sys.pipe() → readfd, writefd
A pipe. It holds 4096 bytes (a Linux pipe holds 64 KiB; a computer's memory is its RAM): a writer
waits for room, a reader for data. A write of at most 4096 bytes (POSIX's `PIPE_BUF`) is atomic:
it waits until all of it fits, so it's never split around another writer's data; a larger one may
be. So the write end is ready for `poll`'s `OUT` only with 4096 bytes free (empty), as Linux's is
with `PIPE_BUF` free. The read end reads the end of file once every write end is closed.

### sys.isatty(fd) → boolean
Whether the descriptor is a terminal.

### sys.fileno(file) → fd
An `io` file's descriptor. Not a kernel call; `ld.lua` adds it. What the file has already read into
its buffer, `poll` does not see (as with C's stdio).

## Paths

All take paths. They return `nil`, a message and an errno when they fail.

### sys.stat(path) → table
`{type, size, modified, path, mount, target}`. `type` is `"file"`, `"directory"`, `"link"` or
`"device"`. `path` is where it is with links followed, `mount` its mount's path. `modified` is, on a
disk, the world's time when it last changed, in milliseconds (a tick is 50); on `/tmp`, 0.

### sys.lstat(path) → table
As `stat`, but a link itself: `type` is `"link"` and `target` is where it leads.

### sys.readlink(path) → target
A link's target.

### sys.realpath(path) → path
The path with every link followed. It must exist.

### sys.mkdir(path), sys.rmdir(path), sys.unlink(path) → true
Make a directory, remove an empty directory, remove a file or a link (never what it points to).

### sys.rename(from, to), sys.link(from, to) → true
Move a name (a link moves as itself); make a hard link. Hard links are not supported by any filesystem:
`link` fails with `EPERM` once the names are good.

### sys.symlink(target, path) → true
A symbolic link at `path`. The target is kept as given, and need not exist. A relative target is
followed from the link's directory.

### sys.chdir(path) → true, sys.getcwd() → path
Change and read the working directory.

### sys.statfs(path) → table
`{type, size, used}` of the filesystem holding the path: `"hfs"`, `"devfs"`, `"sysfs"` or `"tmpfs"`,
and its size and use in bytes.

### sys.mount(source, target[, fstype]) → true
Mounts `source` on `target`: a disk by its bus address (`sata:1`, or `id:<uuid>`; it must be an hfs
disk), `"tmpfs"` for a new filesystem in memory, `"devfs"` or `"sysfs"`. Fails with `EBUSY` if something is
mounted there, `ENODEV` for a non-storage device, `EINVAL` for a raw disk.

### sys.umount(path) → true
Unmounts. `EBUSY` while files are open on it.

### sys.mounts() → list
What is mounted, `{source, path, type}` each, sorted by path.

### sys.image(path) → function
A Lua file as a function, its text compiled once and shared by every process that runs it, as a page
cache shares a program's text. Called with a table for globals and its arguments. A file that doesn't
compile fails with `ENOEXEC`. This is how `loadfile` and `require` work.

## Processes

### sys.spawn(path, argv, opts) → pid
Starts a process (`posix_spawn`) running `path`, a Lua file, with `argv` as its arguments (a list
of strings), as the caller's child. `opts` may hold:

| Option | Meaning |
|---|---|
| `fds` | The child's descriptors: `{[0] = a parent fd, ...}`. 0, 1 and 2 are inherited when not given; others aren't (close-on-exec). A value of `false` starts it closed. |
| `env` | The child's environment, a table; the caller's if not given. |
| `ignore` | A list of signals it starts ignoring, like `{"SIGINT"}`. |
| `default` | A list of signals it starts with their default action, though the caller ignores them (an ignored signal stays ignored otherwise, as across exec): `posix_spawn`'s `SETSIGDEF`. |
| `pgid` | `0`: a process group of its own. |
| `setsid` | A session of its own, a group of its own. Its controlling terminal is its standard input's, if that is a terminal with no session; else it has none, so no terminal's signals reach it (a daemon). |

An ignored signal stays ignored in the child; handlers don't carry over. Fails with `ENOENT` for a missing
file, `EACCES` for a directory, `EBADF` for a bad descriptor in `fds`.

### sys.waitpid(pid[, "nohang"]) → pid, how, value
Waits for a child that ended (`-1` for any), and reaps it. `how` is `"exited"` (`value` its
status) or `"killed"` (`value` the signal). With `"nohang"`, `0` if none has ended. `ECHILD` when
there is nothing to wait for.

### sys.exit([code])
Ends the process at once, as `_exit(2)`: what `io` still holds in its buffers is not written.
`os.exit` writes it first and then calls this, as C's `exit(3)` does, so a program that writes with
`io.write` ends with `os.exit`.

### sys.getpid() → pid
### sys.kill(pid, signal) → true
Sends a signal (`"SIGTERM"` by default). A negative `pid` is a process group. `ESRCH` for no such process.

### sys.signal(name, disposition) → old
What the process does with a signal: a function (a handler, called with the signal's name), `"ignore"`
or `"default"`. Returns the old one. `SIGKILL` can't be caught. By default a signal ends the process,
except `SIGCHLD` and `SIGWINCH`, which are ignored.

A handler runs as soon as the signal comes, even while the program is computing. It interrupts the
main thread (for `SIGPIPE`, the thread that was writing), which goes on where it was when the handler
returns. A call that was waiting returns `EINTR`. Other threads keep running. The same signal sent
again meanwhile waits, and comes once. An error in a handler ends the process with status 1. Keep
handlers small: set a variable and let the program act on it.

### sys.environ() → table
The environment the process started with, a copy.

### sys.processes() → list
Like `/proc`: `{pid, ppid, pgid, path, argv, state, threads}` each, `state` being `"running"`, `"sleeping"` or `"zombie"`, `threads` how many it has (its main thread too).

### sys.sleep(seconds) → true
Waits, in game time.

## Threads

A process's threads are the kernel's tasks: see [Threads](/mcos/threads/), and the `thread` library over
these calls.

### sys.thread(f, ...) → tid
A new thread of the process, running `f(...)`: its id (from the pids' numbers).

### sys.join(tid[, seconds]) → true, results... | false, error
Waits for a thread to end: `true` and what it returned, or `false` and its error (`killed`: cancelled).
`ETIMEDOUT` after `seconds`, `EDEADLK` joining itself, `ESRCH` for no such thread. Once joined, it's gone.

### sys.cancel(tid) → true
Ends a thread where it is; its mutexes are let go.

### sys.gettid() → tid
The calling thread's id; the main thread's is the process's pid.

### sys.threads() → list
The process's threads, `{tid, state}` each: `running`, `suspended` (waiting in a call), or `dead` (ended, not yet joined).

### sys.mutex() → id, sys.lock(id[, seconds]) → true, sys.unlock(id) → true
A mutex of the process. `lock` waits until no other thread holds it (`EDEADLK` if the caller does,
`ETIMEDOUT` after `seconds`); `unlock` lets it go (`EPERM` unless the caller holds it).

## Waiting for several things

### sys.poll(fds, seconds) → ready
Like `poll(2)`. `fds` maps each descriptor to the events wanted, a set: `{IN = true, PRI = true,
OUT = true}`. `IN` means a read won't wait, `OUT` that a write won't, `PRI` that something exceptional
happened (a device has something for the file). `HUP` and `ERR` are reported whether asked or not. Returns a table
mapping each descriptor with something to report to the events that are true. With `seconds` it waits
that long; without, as long as it takes; if time ran out with nothing ready, the table is empty.

```lua
local ready = sys.poll({[sock] = {IN = true}, [0] = {IN = true}}, 1)
if ready[sock] then print(sys.recvfrom(sock)) end
```

A tty is ready to read when a line is; a pipe when it has data; a listening socket when somebody waits to be accepted; a disk's
file always. A device's file has `PRI`
while a [queue](/concepts/queues/) of the device's has something for it, so a program can wait for a device,
for a limited time or beside other files, then take it (`sys.ioctl(fd, "next")`). `queues`,
a list of names beside it, is which queues it's for: `{PRI = true, queues = {"actions"}}` waits for a result,
whatever else has come (`EINVAL`: the device has none of that name).
A file open only to write has no `PRI`. A device that does
[one action at a time](/concepts/interrupts/#one-action-at-a-time) has `OUT` when it can take an action, and a
sound card's file while it has room, after a write that filled it once it has played down to half.
A device that's no longer on the bus has `HUP`.

A time limit, here and in `sys.sleep`, `sys.join` and `sys.lock`, is a number of seconds, 0 or more: a
negative one, or one that isn't a number (`0/0`), is `EINVAL`.

### sys.inotify() → fd, sys.watch(fd, path)
`inotify` makes an open file whose reads are file changes, a line each: `CREATE`, `MODIFY`, `DELETE`,
`MOVED_FROM`, `MOVED_TO`, each followed by the path (`MODIFY /log`), and `OVERFLOW` with no path
(notices were dropped, as 16384 wait unread, or a disk was formatted: look again). `watch` adds a path; watching a directory
reports its entries too. A [battery's charge](/mcos/dev/#the-computer-itself) can be watched as well. Poll it as any file.

```lua
local fd = sys.inotify()
sys.watch(fd, "/home")
print(sys.read(fd))   -- waits: e.g. "CREATE /home/new.txt"
```

## Terminals

### sys.openpty() → master, terminal
A pseudo-terminal, as `openpty(3)`. What the master writes is typed on the terminal end (through the line
discipline: echo, editing, Ctrl+C); what the terminal shows is what the master reads. Closing the master
hangs the line up (SIGHUP, then end of file and `EIO`).

### sys.ioctl(fd, op, ...)
What a file's driver does besides reading and writing. **A device's** file takes its device's [methods](/devices/), by name, with their
arguments: `sys.ioctl(fd, "walk", 3)`. A command waits until the device can take it, not until it has ended. On the file of any device with [queues](/concepts/queues/) there is one of the
kernel's own: `next([queue[, n]])`, the next item, waited for.
[/dev and /sys](/mcos/dev/#a-devices-methods-are-its-ioctls) has them all, and their errnos.

**A terminal's**, by Linux's names:

| op | Does |
|---|---|
| `TCGETS` | The termios settings: its flags (booleans) and `vmin` and `vtime` (integers). |
| `TCSETS` | Sets them from a table: the flags `icanon`, `echo`, `echoe`, `echoctl`, `isig`, `icrnl`, `onlcr`, `iutf8`, and `vmin` and `vtime` (0 to 255), a raw read's wait, as POSIX's MIN and TIME: with `vmin 0 vtime 0` a read takes what's there now; with `vmin 0`, the first byte, or `vtime` tenths of a second (nothing then); with `vtime 0`, `vmin` bytes; else the first byte, then `vmin` bytes or `vtime` after the last. |
| `TIOCGWINSZ` | Returns columns, rows. |
| `TIOCSWINSZ` | A pty's size, `{columns, rows}`; sends `SIGWINCH` to the program in front. |
| `TIOCSTI` | Puts bytes into the input as if typed. |

**A sound card's** has [OSS's names](/mcos/dev/#sound) too, and **a socket's** are in [Networking](/mcos/networking/#ioctls). Anything else
fails with `ENOTTY` or `EINVAL`.

## Sockets

See [Networking](/mcos/networking/) for how they behave.

### sys.socket([kind[, domain]]) → fd
`"dgram"` (UDP, the default) or `"stream"` (TCP), over the network cards. With the domain `"inet"`, a
socket is one on [the internet](/mcos/networking/#the-internet), through an internet card, and `address` below is a host's name or
address.
### sys.bind(fd, port) → port
The port it's on.
### sys.sendto(fd, data, address, port) → count
Sends a datagram.
### sys.recvfrom(fd) → data, address, port
The next datagram, and who sent it. It waits for one.
### sys.recvmsg(fd) → data, address, port, info
As `recvfrom`, and where the datagram came in: `{interface, to, distance}` (the card's interface name,
its address, and how far the datagram came, in blocks), as `recvmsg`'s `IP_PKTINFO` says.
Not on an `"inet"` socket.
### sys.listen(fd[, backlog]) → true
Takes connections on its port. `backlog` is how many may [wait to be accepted](/mcos/networking/#tcp).
### sys.accept(fd) → fd, address, port
The next connection, a new descriptor, and who opened it. It waits for one.
### sys.connect(fd, address, port[, options]) → true
Waits until it's open. On an `"inet"` socket `{tls = true}` makes the connection TLS's. On a socket set `O_NONBLOCK` it's
`EINPROGRESS` at once: `sys.poll`'s `OUT` says when it's done, and `connect` again how it went (`EALREADY`: not yet).
### sys.shutdown(fd) → true
No more will be sent: the other end reads its end, and reading goes on.

## The computer

### sys.devices() → list
The devices on the [bus](/concepts/bus/) as the kernel knows them, in bus order: `{name, id, path, type,
label, get, set}` each. `name` is `storage0`, `path` the slot (nil if not in one), `get` and `set`
whether it has those methods. The kernel's list can be a moment behind a hot-plug.

A device's label is set with its file's `setLabel` ioctl (`sys.ioctl(fd, "setLabel", "backups")`;
`""` or `nil` clears it), kept on the device's item. `EINVAL` for one that can't be (more than 32
characters, or not printable), `EPERM` for a device with no item to keep it on.

### sys.gethostname() → name, sys.sethostname(name) → true
The host's name. Until it is set, the first network card's address, or `localhost` with none. A name is
letters, digits, `-` and `.`, at most 64; `""` unsets it.

### sys.time() → seconds
The real-time clock, the world's game time, in seconds since the world's epoch.

### sys.uptime() → seconds
Since boot.

### sys.sysinfo() → table
`{totalram, usedram, freeram, uptime, procs}`, memory in bytes.

### sys.klog(after) → list
The kernel's log (the last 200 entries, or the [boot option](/mcos/boot/#the-command-line) `log_entries`' number) since the entry numbered `after`, oldest first: `{seq, time,
source, id, text}` each: devices joining and leaving, mounts, crashes, the kernel's messages; never what a
device gives. `"clear"` empties it. `dmesg` reads it.

### sys.reboot(how)
`"poweroff"` or `"restart"`: every process ends (its files closed, so the disks get what was
written), then the computer turns off, or restarts. Anything else fails with `EINVAL`: the board has
no halted state (a CPU stopped with the power on), only these clean ways out.

## Libraries

These are ordinary Lua libraries in `/lib`, loaded with `require`.

### fs
Conveniences for files, over `sys`. Failed calls return `nil`, a message naming the path, and the errno.
`fs.join(...)`, `fs.name(path)`, `fs.stat`, `fs.lstat`, `fs.readlink`, `fs.realpath`, `fs.symlink(target,
path)`, `fs.exists(path)`, `fs.isdir(path)`, `fs.list(path)` (entries `{name, type}`, sorted),
`fs.command(name[, path])` (where a command is, as `execvp` looks it up), `fs.mkdir(path[, parents])`,
`fs.remove(path[, recursive])`, `fs.copy(from, to[, recursive])`, `fs.move(from, to)` (across
filesystems by copying), `fs.pattern(glob)` and `fs.glob(glob)` (the paths a shell pattern matches).

### thread
Threads of a process: `thread.create`, `t:join`, `t:kill`, `t:status`, `thread.current`, `thread.mutex`.
See [Threads](/mcos/threads/).

### serialization
Lua values as text, and back. `serialization.serialize(value[, pretty])` gives Lua source for nil,
booleans, numbers, strings and tables of those (keys sorted); a function, a thread or a table met again
inside itself is an error, unless `pretty`, which is for reading. `serialization.unserialize(text)` gives
the value, or `nil` and why.

### http
`http.request(url, options)` makes a request through the internet card, following redirects when
`options.follow` (up to 20, each judged by the card again), and gives the response `{status, message,
headers, url}` and the body's reader, or `nil`, why in words and the failure. `body:read(n)` gives what
has come, at most `n` bytes, waiting for some; `""` at the end; or `nil`, words and the failure.
`body:close()` ends the request. The options are `method`, `headers`, `body`, `follow` and `device`
(the card's file; the first internet card's when left out). `http.resolve(base, location)` resolves a
`Location`.

### readline
Line editing, as GNU readline does it, for programs that read lines. `readline.new({complete =
function(before, word) ..., breaks = "[ \t]"})` makes an editor with its own history; `editor:read(prompt)`
reads a line, or gives `nil` and `"EINTR"` for Ctrl+C, or `nil` at the end of input. The terminal goes
raw while a line is typed. `lua` and `sh` both use it.

### devices
The devices on the bus as tables of their methods, over `/dev`, `/sys` and inotify. See
[The devices library](/mcos/devices-library/).

### wcwidth
How many cells a character takes on the screen (0, 1 or 2), as the terminals lay it out.

### rsh
The remote shell's protocol, for `rsh`, `rshd` and `rcp`. See [Remote shell](/mcos/remote-shell/).

## The standard library

`ld.lua` sets up each program with Lua's base library, `coroutine`, `string`, `table`, `math` and
`utf8`, and its own `io`, `os`, `print`, `require`, `package`, `loadfile` and `dofile`. `debug` has
`traceback`, and Lua's debug hooks (`sethook`, `gethook`) for the program's own coroutines.

- `io` is C's stdio: a file buffers (a terminal's output by line), and `file:read(n)` waits until it has all
  `n` bytes or the end. A program that passes a stream on reads the descriptor instead.
- `io.popen(command, mode)` runs the command through `sh`; closing the file waits for it and gives its
  status, as `os.execute`'s.
- `os.execute(command)` runs the command through `sh` and waits for it, as C's `system`: `true` (or
  `nil`), `"exit"` and its status, or `nil`, `"signal"` and the signal that ended it. ^C is the
  command's while it runs (the caller ignores `SIGINT` meanwhile). With no command, whether there's a shell.
- `os.time` and `os.date` use the world's calendar: days from 1, each day twenty-four game hours (1200
  real seconds), the epoch at the first day's sunrise, 06:00. `os.date`'s fields are `day`, `hour`,
  `min`, `sec` and `yday`; its formats are `%d %H %M %S %T %R %s %c %n %t %%`.
- `os.getenv(name)` and, not in Lua's `os`, `os.setenv(name, value)` for the environment children get.
- `package.path` is `/lib/?.lua;/lib/?/init.lua;/usr/lib/?.lua;./?.lua`.

A program that returns an integer exits with it. One that returns `false` or `nil` and a message prints
the message to standard error and exits 1. An error prints the message and a stack traceback to standard
error and exits 1.

### Finalizers

A finalizer (`__gc`) works, with one thing to know: Lua calls it on whatever is running when the garbage is
collected, so on mcos it can run in another process, or in the kernel. (On Linux, a process's
finalizers run only in that process.) Keep one short, make no system calls in it, and be sure it
returns. One that never does:

- **in another process**, keeps that process from going on until it's killed (killing the program that
  set the `__gc` doesn't help); the others run on;
- **in the kernel**, hangs mcos: its scheduler can't go on, so nothing runs again and `Ctrl+C` does
  nothing. Turn the computer off and on with its power button.

Only that computer is affected. The server and the other computers run on, and the world saves as
always; a computer saved while it hangs loads still hanging. To clean something up at a known moment,
use Lua's to-be-closed variables (`local f <close> = ...`), which run in your own program.

Metamethods can do the same. The kernel uses a system call's arguments as you pass them, so a table
with a `__pairs` given to `sys.poll`, for one, has it called in the kernel; and all strings share one
metatable, the kernel's too. They're yours to use: only be sure they return.

## A complete example

A program that logs the weather to a file, as most are written: the sensor by the [devices library](/mcos/devices-library/), the log by
`io`. It opens the log for each line, as a disk's file shows what's written only once it's closed.

```lua
{% include weather-log.lua %}
```

[Programming with sys](/mcos/sys-guide/) has programs that use `sys` itself.
