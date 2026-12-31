---
title: Talking to devices
section: Your own OS
order: 4
---

Your shell from [A command shell](/os/shell/) can already reach every device on the bus. This page
uses it on a [redstone card](/devices/redstone-card/): setting its output, reading its queues, and
running a program you write for your OS. The same steps work for any device: its page in
[Devices](/devices/) lists its methods.

## What you need

- [ ] Your OS disk with the shell's `/init.lua`, booted with `efibootmgr -n 0` and `reboot`.
- [ ] A [redstone card](/devices/redstone-card/) in the computer, and a redstone lamp against the
  case's north side (or any side: change `north` below to it).

## The whole thing

A program for your OS, `/blink.lua` on your OS disk (beside `/init.lua`):

```lua
{% include os-blink.lua %}
```

[Download os-blink.lua](/examples/os-blink.lua)

At your OS's prompt:

```
# methods redstone
get([sides]): every face as {level ..., powered ...} by name ...
set(sides): sets each face named: powered, the signal it puts out (0 to 15) ...
# call redstone set {north = {powered = 15}}
1
# call redstone set {north = {powered = 0}}
3
# queues redstone
actions: 2 of 512, lossless: ...
events: 0 of 512, lossy: ...
# wait 1
exp:0 actions
# read redstone actions
{action = 1, event = "set", ok = true, result = {down = {level = 0, powered = 0}, ..., north = {level = 15, powered = 15}, ...}, seq = 2}
# run /blink.lua 3
blink 1
blink 2
blink 3
```

The lamp lights at the first `call`, goes dark at the second, and blinks three times with `run`.

## Step by step

### 1. Find out what it can do

`methods redstone` asks the board for the card's methods (`board.methods`) and each one's line of
documentation (`board.doc`). Every device describes itself this way, so `methods` works on a device
you've never used: try it on `sata:0` or `eeprom`.

### 2. Call a method

`call redstone set {north = {powered = 15}}` is the same as this line in a program:

```lua
board.invoke("exp:0", "set", {north = {powered = 15}})
```

`set` takes a table of faces, each with the signal to put out (`powered`, 0 to 15). It's an *action*:
it answers at once with its number, and how it went comes later, as a *result*, whose `result` has every
face as it is then: `level` is the signal there, `powered` this card's own. Faces are `north`,
`south`, `east`, `west`, `up` and `down`, or `front`, `back`, `left` and `right` from the case's front
(see [Faces](/concepts/faces/)).

### 3. Read its queues

What a device has for you waits in its [queues](/concepts/queues/) until a program reads it, and while
one has something its [interrupt](/concepts/interrupts/) is on. `queues redstone` (`board.queues`) lists
the card's two: `actions`, how each `set` of yours went, and `events`, each face the world or another
card changed (a lever, say).

- `wait 1` waits up to a second for any device's interrupt (but the keyboard's) and names the ones
  that are on, and which of their queues has something: `exp:0 actions`, the card's results.
- `read redstone actions` (`board.read`) takes the oldest: here, how your first `set` went, with every
  face. Its `action` is the number your call answered.
- Read until it answers `nil`, and that queue is empty: its interrupt goes off, and
  `wait` waits again.

That's the pattern for every device: wait, then read the queue you were told. Interrupts are
*level-triggered*: one stays on while its queue has something, so nothing is
missed between the wait and the read.

Flip a lever beside the case, then `wait 1` and `read redstone events`: the item's `level` is the
lever's signal, and `powered` stays your card's own (0), so you can tell a signal coming in from
one your card puts out.

`actions` is *lossless*: a result is never thrown away, so a card with its queue full of yours refuses the
next `set` (`{why = "limit", of = "actions", max = capacity}`) until you read some. `events` is *lossy*: with
too many unread, the oldest goes. So a program that gives actions reads their results, as the one below
does.

A redstone card does [one action at a time](/concepts/interrupts/#one-action-at-a-time): given a `set`
before the last is applied, it answers `false, {why = "busy", id, queue}`, the queue to wait on.
Typed at your shell, it's always been applied by then; a program giving actions in a row
waits for each result (`wait`, then `read`) before the next, as every OS does for a busy device.

### 4. Run a program

`run /blink.lua 3` loads `/blink.lua` from the boot disk and runs it with `3` as its argument
(`arg[1]`). The program:

- finds the first redstone card on the bus with `board.list()`, by its type;
- sets the face on, sleeps half a second (`board.waitForInterrupt` with no device to wait for), reads how the set went; sets it off, sleeps and reads again, as many times as asked;
- prints with your OS's `print`, which `run` gives it;
- returns, and your shell's prompt comes back.

This is all a program is to your OS: a Lua file it loads and calls. In mcos, a program is far more
(a process of its own, files, signals), but every one of those is code like your shell's, built on
the same `board` calls.

## Where to go from here

- **More commands.** A `sleep`, a `blink` of your own, a `label` that calls `board.setLabel`: each
  is a function in the `commands` table.
- **Other devices.** A [network card](/devices/network-card/)'s `send` and its `data` queue let two of your
  computers talk; a [sound card](/devices/sound-card/) plays samples. Their pages list every method.
- **Running two things at once.** Your shell runs one command at a time. An OS that runs several
  programs uses Lua's coroutines, one a program, and the board's `trap` and `addstop` to switch
  between them, as [mcos](/mcos/) does. A program that never stops is stopped for you, when its
  [slice](/concepts/persistence/#what-a-budget-means) runs out. One that runs out while your OS's own
  code runs stops nothing, so ask `board.expired()` before you let a program go on after serving it:
  it says whether a slice has run out since you last asked. The [firmware's comments](https://github.com/payonel/modularcomputers/blob/master/common/src/main/resources/data/modularcomputers/lua/cpu/machine.lua)
  explain them, and mcos's kernel (`/init.lua` on any mcos disk) is a whole OS built on them.

Back to [Your own OS](/os/).
