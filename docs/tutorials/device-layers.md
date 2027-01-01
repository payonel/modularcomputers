---
title: One device, three ways
section: Tutorials
order: 7
---

One job, done at each of the three layers a program can reach a device from (see
[Three ways to reach a device](/concepts/device-layers/)): **when the lever on the computer's west
side flips, the lamp on its east side follows**, and the screen says so. The same redstone card, the
same [queues](/concepts/queues/); only the code around them changes. Then the same three ways for a robot's walk.

## What you need

- [ ] A computer with mcos (see [Your first computer](/tutorials/first-computer/)), with a
  [redstone card](/devices/redstone-card/) in it (`ls /dev` lists `redstone0`).
- [ ] A lever on the case's west side and a redstone lamp on its east side. (Other sides: change
  `LEVER` and `LAMP` at the top of each program.)
- [ ] For layer 1, a second disk for an OS of its own (see [Booting your own code](/os/boot/)), in place
  of the first, or beside it with a [tier 2 CPU](/hardware/cpu/): a tier 1's bus holds four devices, and
  a fifth (the screen) would be left off.

## The whole thing

**Layer 1, the board:** `/init.lua` on its own disk, an OS of its own:

```lua
{% include layers-board.lua %}
```

**Layer 2, mcos's `sys`:** `/home/lamp-sys.lua`:

```lua
{% include layers-sys.lua %}
```

**Layer 3, the `devices` library:** `/home/lamp-devices.lua`:

```lua
{% include layers-devices.lua %}
```

Run them:

```
$ lua /home/lamp-sys.lua            # layer 2: flip the lever, watch the lamp; Ctrl+C to stop
$ lua /home/lamp-devices.lua        # layer 3: the same
$ efibootmgr -C -d storage1 -L lamp # layer 1: its own disk (storage1), booted once
$ efibootmgr -n 0
$ reboot
```

Each prints `watching the lever`, then `lever on` and `lever off` as you flip it.

## Layer 1: the board, step by step

Your OS is the only code running, so it does everything a driver would.

1. **Find the card.** `board.list()` gives every device on the bus, each `{address, type, id}`; the
   program keeps the first `redstone` one's address (`exp:0`, its slot).
2. **Sleep until it has something.** `board.waitForInterrupt(nil, card)` stops the computer, drawing only
   its waiting power, until one of the card's queues has something, and answers which: `woke[card]` is
   `{"events"}` once a face changed. `nil` is no time limit.
3. **Read everything it has.** `board.read(card, "events")` answers `true` and the card's oldest
   change, `{event = "change", face, level, powered, seq}`, or `true, nil` when it has none left. Reads
   never wait, so the inner loop reads until `nil`: then that queue's interrupt is down, and the next
   wait sleeps. (Interrupts are level-triggered: a change that comes while the OS is busy keeps it up, so
   the next wait returns at once. Nothing is missed.)
4. **Act.** `board.invoke(card, "set", {east = {powered = 15}})` lights the lamp. Its result comes in the
   card's other queue, `actions` (`{event = "set", ok = true, ...}`, no face); the program reads it too,
   to know the card is free, and as a card with its results unread would in the end refuse more. (A
   second `set` before the first's result answers `false, {why = "busy", id, queue = "actions"}`: the
   card does one action at a time.)

## Layer 2: `sys`, step by step

Under mcos the kernel owns the card; the program asks for it by its file.

1. **Open its file.** `sys.open("/dev/redstone0")` gives a file descriptor. The kernel named the card
   `redstone0`: the first redstone card on the bus.
2. **Say what it wants.** `sys.ioctl(fd, "listen", "events")`: the file is given what the world changes,
   and not the results of the program's own sets, which it doesn't read. (A file open to read that's
   given results and never reads them would, in the end, hold the card up: see
   [Queues](/concepts/queues/#read-what-your-file-listens-to-or-hold-others-up).)
3. **Sleep until it has something.** `sys.poll({[fd] = {PRI = true}})` blocks the program (other programs
   run meanwhile) until the file has an item to read, which is what `PRI` says. It's layer 1's
   `board.waitForInterrupt`, and it can wait for several files at once, or for a limited time.
4. **Read its change.** `sys.ioctl(fd, "read")` gives the next one. Like the board's calls, an ioctl never
   waits: with nothing there, it's `nil`.
5. **Act.** `sys.ioctl(fd, "set", {east = {powered = 15}})`. A file's ioctls are its device's methods, by name, with
   the arguments given; `read` and `listen` are the kernel's two.

The file's text is the card too, which is handy at the shell:

```
$ cat /dev/redstone0
north 0 0
south 0 0
east 15 15
west 15 0
up 0 0
down 0 0
$ echo "set east 0" > /dev/redstone0
```

(A line a face: its level, then this card's own signal. A line written is a call of the card's
`set` method, by its name, as the ioctl is: `set east 0` is `set({east = {powered = 0}})`.)

## Layer 3: `devices`, step by step

The same file and the same calls, with the waiting done for you.

1. **Open the card by name**, as a table of its methods: `devices.open(devices.wait("redstone"))`.
   `devices.wait` gives the first redstone card's name, waiting for one to come onto the bus if none's
   there yet.
2. **Say what it wants, and read it**: `card.listen("events")`, then `card.read()`, which waits for the next
   change: the poll and the read in one. `devices.event(card, 5)` is the same read with a time limit: it gives up after 5 seconds with
   `nil, "timed out"`.
3. **Act**: `card.set({east = {powered = 15}})`, the file's ioctl, once the card can take it.

Learn a device from its table: `for name, method in pairs(card) do print(method) end` prints each
method's description, its arguments first (from `/sys/class/redstone/redstone0/methods`).

## The same for a robot

A [bot golem](/hardware/bot-golem/)'s robotics device works the same way: start a move, then read its
result (`walk`: `ok`, or not and why). A move answers at once, with its number; its result comes when
it's over, with that number as its `action`. It does
[one action at a time](/concepts/interrupts/#one-action-at-a-time): at layer 1 a move given while
one runs answers `false, {why = "busy", id, queue}`, what to wait for (then give it again); at layer 2
it's the same refusal, `EBUSY`, and `sys.poll`'s `OUT` waits until the robot can take one; layer 3 waits,
its thread only, so moves given in a row happen in order.

```lua
-- Layer 1 (an OS of its own): its address is "exp:3", where it's soldered.
local _, action = board.invoke("exp:3", "walk", 3)
local done
repeat
  board.waitForInterrupt(nil, {"exp:3", "actions"})
  _, done = board.read("exp:3", "actions")
until done and done.action >= action
```

```lua
-- Layer 2 (mcos's sys):
local sys = require("sys")
local fd = assert(sys.open("/dev/robotics0"))
assert(sys.ioctl(fd, "walk", 3))
sys.poll({[fd] = {PRI = true, queues = {"actions"}}})  -- sleeps until there's a result
local done = sys.ioctl(fd, "read", "actions")
```

```lua
-- Layer 3 (devices):
local devices = require("devices")
local robot = assert(devices.open("robotics0"))
robot.walk(3)
robot.turn("right")                   -- (waits for the walk: the robot does one at a time)
local walked = robot.read("actions")  -- the walk's result: ok, or not (its why says why)
local turned = robot.read("actions")  -- the turn's, waiting for it
print(walked.ok, turned.ok)
```

What the world does to the robot meanwhile (a shove, a fall) comes in its other queue, `events`, so it
never gets between a program and its results.

## When it goes wrong

- **Nothing happens when you flip the lever:** check the sides (`cat /dev/redstone0` shows the west
  face's level change), and that the program's still running (`ps`).
- **`no redstone card`** (layer 1), **`No such file or directory`** (layer 2), or nothing said at all
  (layer 3 waits for a card to come): the card isn't in the computer, or its bus is full (`lsdev`).
- **The lamp stays lit after the program ends:** a card's signal stays as it was set. `echo "set east 0" >
  /dev/redstone0` turns it off.

Next: [Coming from OpenComputers](/tutorials/from-opencomputers/).
