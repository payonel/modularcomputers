---
title: The devices library
section: mcos
order: 75
---

`devices` is how a program uses the bus's devices: open one by name, and call its methods as functions. With
`io` for files and the screen, it's all most programs need.

Its calls are simple because they wait: `robot.walk(3)` returns once the robot has begun, after whatever it was doing, and
`robot.wait(sid)` returns when that action has ended. Meanwhile other programs run, and the program's own other
[threads](/mcos/threads/).

```lua
local devices = require("devices")

for _, device in ipairs(devices.list()) do
  print(device.name, device.type)
end

local robot = assert(devices.open("robotics0"))
local sid = robot.walk(3)                      -- the device's walk, once it can take it: its number
print(robot.wait(sid).ok)                      -- how it went, waiting for it
for name, method in pairs(robot) do
  print(name, method)                          -- each method's description
end
devices.close(robot)
```

It's plain user space, as libudev is on Linux, over what any program can reach: a device's file in
[`/dev`](/mcos/dev/), whose ioctls are its methods, and `/sys`, which describes them.
[`sys`](/mcos/sys-api/) is the layer under it.

## Functions

### devices.list([type]) → list

The devices on the bus (only those of `type`, when given), each `{name, type}`, by name: `name` is
its `/dev` file's (`robotics0`), `type` its kind (`robotics`).

### devices.open(name) → device, or nil and why

The device (`robotics0`, or `/dev/robotics0`) as a table of its methods. Each is called as a
function, `device.method(args...)`, and answers as the method does (nil, why, the errno and the failure's
table when it fails), waiting first for the device to be able to take it
([one action at a time](#one-action-at-a-time)); `tostring` of one is its description, its arguments first. `pairs` over the table lists its
methods, and nothing else is in it but, for a device with [queues](/concepts/queues/), `event`, and, for one
that has actions, `wait`. Its file stays open until `devices.close`. Fails with `no such
device`.

### devices.info(device) → {name, type, id, path, label, methods, fd}, or nil and why

What a device is: one opened, or one by its name (`devices.info("operator0")`, or
`"/dev/operator0"`): its name, type, id (`id:...`, the same wherever it's connected), path (its
slot, `exp:1`; `""` when it's cabled), label (`""` when it has none), its methods' names, a list,
and `fd`, an opened one's file descriptor (for `sys.poll`; `-1` when it isn't open). Every field is
always there, as in a device's own answers.

```lua
local devices = require("devices")
for _, device in ipairs(devices.list()) do
  local info = devices.info(device.name)
  print(info.name, info.type, info.path ~= "" and info.path or "cabled", table.concat(info.methods, " "))
end
```

### device.wait(sid[, seconds]) → result, or nil and why

How an action went. An action (`walk`, `set`, `craft`) returns its number as it starts; `wait`, given that number,
returns once it's over, with its result: a table, `ok` or not and `why`.

```lua
local devices = require("devices")
local robot = assert(devices.open("robotics0"))
local sid = robot.walk(3)
local ret = robot.wait(sid)
if not ret.ok then
  print(ret.why)                           -- blocked, say
end
```

With `seconds`, it gives up after that long: nil and `timed out`. Given the answer of an action that couldn't start (nil
and why), it returns that, so `robot.wait(robot.turn("right"))` gives a result or why there's none.

It reads the device's results in order until that one, and those before it are gone. So wait for
actions in the order you gave them. What else happens meanwhile (a shove) stays for `event`.

### device.event([seconds]) → item, or nil and why

The next thing that happens on the device, waiting for it: what the world did, and how any program's action went, in the
order they came. Its `event` says what it is: a redstone card's `change`, a robot's `notice`, or the name of the action that
ended (`walk`). An opened device gives what comes after its opening, never what came before.

```lua
local devices = require("devices")
local card = assert(devices.open("redstone0"))
local item = card.event(5)                 -- for at most 5 seconds: nil and "timed out" after that
if item and item.event == "change" then
  print(item.face, item.level)
end
```

A result that `event` has given is taken: a `wait` for it doesn't see it. So for each action, use one or the
other.

A program that gives actions **takes their results**, with `wait` or `event`: a result can't be
dropped, so those nobody takes hold the device up in the end, for every program
([Queues](/concepts/queues/#take-what-your-file-is-given-or-hold-others-up)).

### One opened device, one thread

Each `devices.open` is its own file, and the kernel gives each its own copy of everything. So two threads, or two
programs, that each open the robot each see all of it. Threads that share one opened device share its one copy:
whichever reads first has the item, and the other's `wait` may never see its result. Open it once in each thread.

### devices.sync(device) → true

For a device that does [one action at a time](#one-action-at-a-time): waits until no action of its own is
under way, and for a [sound card](/devices/sound-card/), until all that was queued has played. Answers
`true`, or nil and why the wait failed (the device gone); `device.sync()` is the same call. It says nothing of how its actions went, and reads none of its queues: how
each went is its result, by `wait`. Fails with `not an opened
device that takes commands` for one that has no such actions.

```lua
local devices = require("devices")
local robot = assert(devices.open("robotics0"))
robot.walk(3)
robot.turn("right")  -- waits for the walk
devices.sync(robot)  -- waits for the turn: it's idle
```

### devices.close(device) → true

Closes its file.

### devices.wait(what[, seconds]) → name, or nil and "timed out"

The name of the first device of type `what`, or named `what`, that's on the bus or comes onto it:
it watches `/dev` with inotify and polls it, so one already there counts, and one that comes
while it looks isn't missed. With `seconds`, it gives up after that long.

```lua
local devices = require("devices")
print("place a charging pad on my cable...")
local name = devices.wait("charger")
local pad = assert(devices.open(name))
print("charging pad here: " .. name)
```

## One action at a time

A device that acts over time runs one action at a time: a robot, a crafting card, an energy field
card, a redstone card, a robotic piston. An action given while another runs **waits**: the call blocks its
thread, and only its thread, until the device is free, then starts and returns its number. It waits the same
way while a field holds the robot, and while the device's results, unread, fill their queue. So a series of
actions runs in order, each starting as the one before ends, and a program that wants to do something else
meanwhile does it in another thread:

```lua
local devices = require("devices")
local thread = require("thread")
local robot = assert(devices.open("robotics0"))
local walker = thread.create(function()
  robot.walk(3)        -- returns as it starts
  robot.turn("right")  -- waits for the walk to end, then starts
  robot.walk(2)
end)
-- ... this thread goes on meanwhile ...
walker:join()
```

Some readings take their turn too (a robot's `position` and `scan`, a redstone card's `get`): they
wait, and answer once the action before has ended; each device's page says which of its
methods are free of this (a robot's `get` and `stop`; a field card's `stop`). `stop` ends what the
device is doing, and an action waiting its turn goes next. Each
action has a result named after its method, `ok` and, when it failed, why:
`{seq = 44, event = "walk", action = 42, ok = false, why = "blocked", name = "minecraft:oak_log", face = "front",
call = {...}}`. `devices.sync` waits until the device is idle (before a field picks the robot up, say: its
walk done).

## Waiting for several things

The simple way to wait for two things is two threads. To wait for several things at
once in one (a device, a socket, the keyboard), poll them all with [`sys.poll`](/mcos/sys-api/#syspollfds-seconds--ready), the device's descriptor
(`devices.info(device).fd`) for `PRI`, and take its item when it's ready:

```lua
local sys = require("sys")
local devices = require("devices")

local robot = assert(devices.open("robotics0"))
local fd = devices.info(robot).fd
while true do
  local ready = sys.poll({[fd] = {PRI = true}, [0] = {IN = true}})
  if ready[fd] then
    local item = robot.event()
    print(item.event, item.ok)
  end
  if ready[0] then
    robot.walk(tonumber(io.read()) or 1) -- (a number typed: that far)
  end
end
```

See [Three ways to reach a device](/concepts/device-layers/) for how this builds on `sys` and the
board.
