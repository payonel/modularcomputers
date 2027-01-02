---
title: Writing programs
section: mcos
order: 35
---
Every mcos program is a Lua script. You write one with [`edit`](/programs/edit/), run it by its
path, and stop it with Ctrl+C. This page is about the one thing that differs most from how Lua
programs are written for other Minecraft computers: **you do not yield, and you do not need an event
loop.** Your program is a plain program. When it has nothing to do, it waits.

## Waiting is how a program idles

A call that has to wait blocks your program until it can finish. The computer runs other things
meanwhile and wakes yours when it is time. There are four ways to wait, and they cover everything:

| To wait for | Use | Example |
|---|---|---|
| Some time | `sys.sleep(seconds)` | `sys.sleep(0.5)` |
| What's typed, a file, a pipe | a read | `io.read()` gives the next line, when there is one |
| A device's next event or result | its `next`, in the [devices library](/mcos/devices-library/) | `card.next("events")` gives a redstone card's next change, as a table |
| Several things at once | `sys.poll(fds, seconds)` | wait for a card to change, a keypress and a timeout together |

`require("devices")` and `io` are all that most programs need: their calls wait, and so do a device's commands, until the
device can take them (`robot.walk(3)` on a robot still turning waits for the turn to end). See
[each device's page](/devices/) for its methods and events, and [the sys library](/mcos/sys-api/) for
`sys.sleep` and `sys.poll`. What's under it all is in [Programming with sys](/mcos/sys-guide/).

## A loop that never ends is fine

This is a whole program. It blinks a lamp forever:

```lua
{% include redstone-blink.lua %}
```
[Download redstone-blink.lua](/examples/redstone-blink.lua)

Put it in a file, and with a [redstone card](/devices/redstone-card/) in your computer and a lamp
against that face of the case, run it:

```sh
edit /home/blink.lua
/home/blink.lua
```

What to notice:

- The loop is `while true do`. Nothing is passed back to a scheduler and nothing calls `yield`.
- `sys.sleep` is the only place the program waits. Between two sleeps it runs at once.
- It never ends on its own. Press **Ctrl+C** in the terminal to stop it.

Even a loop that never waits is not an error. The computer gives your program a fixed slice of work
at a time, [freezes](/concepts/persistence/) it where it is when the slice is spent, and carries on
with the server; your program is thawed in its next slice, exactly where it stopped. It does mean that a loop that does not wait uses all the time it is given, so wait when
there is nothing to do.

## Waiting for a change

A redstone card also tells you when something changed. Its `next`, in the
[devices library](/mcos/devices-library/), waits for that, so this program uses no time at all while the
signal is steady:

```lua
{% include redstone-mirror.lua %}
```
[Download redstone-mirror.lua](/examples/redstone-mirror.lua)

Power the west face of the case and the east face follows it. The program `subscribe`s only to the card's
`events`, as it doesn't read how its own sets went: see [Queues](/concepts/queues/).

## Waiting for an event

A sensor has no state to ask for, only events. Its `next` waits until there is one, and gives it as a table. This program sounds an alarm for each thing the [motion sensor](/devices/motion-sensor/) sees:

```lua
{% include motion-alarm.lua %}
```
[Download motion-alarm.lua](/examples/motion-alarm.lua)

`motion.next()` is the program's whole event loop. Events that come while the alarm sleeps wait
for the next one; when more come than are kept, the oldest go, and the next says how many did, in its `lost`.

## Doing two things at once

Two programs can run at once. End a command with `&` to start it in the background, list the
running ones with [`ps`](/programs/ps/), and stop one with [`kill`](/programs/kill/):

```sh
/home/blink.lua &
ps
```

Inside one program, `sys.poll` waits on several descriptors at once, and says which of them is
ready, so one loop can serve a sensor and the keyboard together.

## If you know OpenComputers

| In OpenComputers | In mcos |
|---|---|
| `event.pull()` in a loop | The device's own `next`, or `sys.poll` for several things |
| `os.sleep(t)` | `sys.sleep(t)` |
| A program that does not yield for a while is killed | No such limit: a busy program is frozen and thawed |
| `component.redstone.setOutput(sides.north, 15)` | `devices.open("redstone0").set({north = {powered = 15}})` |
| `sides.north` | the string `"north"`: faces are strings |
| Components found by address | Devices found by [their names](/concepts/names/) |

The [tutorials](/tutorials/) use these programs step by step.
