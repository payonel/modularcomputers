# Buffered devices: the spec and its build

The design, worked out with the user (2026-10-26 to 28), after a tags-and-queues design was set
aside for being too error-prone (lost events, deadlocks, hard to write for): **a device that acts
over time runs one command at a time; a call while one runs waits.** The user's words: "buffered,
buffer 1"; "if more work needs to be queued, that's why the user should use threads". This file is
the spec the build followed and its checklist.

**How a program reads it all changed since** (the user's, 2026-12-30): `.agents/QUEUES.md`. Where this
file says a command's end event, it's its **result**, in the device's lossless `actions` queue; a notice
is in its lossy `events` queue; `pull` is gone (`board.read`), an action answers its number, not `true`,
and mcos's files each have pipes of their own.

## The spec

### Kinds

- A **buffered** device runs at most one command at a time (`Buffered`, a Java interface): robotics
  (the crafting card's actions too, through its robot), the energy field card, the redstone card,
  the robotic piston. Every other device is **direct**, and answers as it does today (the sound card
  and the internet card included: they're streams with their own flow control, a write taking what
  fits, a read answering "not yet", not one command at a time).
- A buffered device's methods are **commands**, except those it names **free** (its live state,
  `get`; its events, `pull`; `stop`): a free method answers at once, always.
- A command is **active** from its start until it ends; one that's done at once (a `use`, a
  `setPathfinding`, a read like `position`) ends as it starts.

### Layer 0: the board

- A command to an idle device starts, and answers at once: `true` and what it answers (a read: its
  answer; an action: `true`, its outcome to come).
- A command while another is active is refused at once with `busy`, doing nothing. A robot held in
  a field refuses commands with `held` (its robotics is frozen).
- A command that runs over time ends in an event (news, as any device's), named after its method
  (one done at once, a read or a `capture`, answers in its call: no event, so the stream isn't
  noise for programs waiting on real ends; a build decision, 2026-10-28):
  `{event = "walk", ok = true}`, or `{event = "walk", ok = false, why = "blocked", name = "minecraft:oak_log", face = "front"}`; one cut short by `stop` ends `ok = false, why = "stopped"`. It's also the device's "idle
  again", its interrupt pending until the event is taken.
- No queue, no tags, no fault state: a command's failure ends that command only, and the next runs
  as any would.

### Layer 1: mcos

- A command to a busy (or held) device blocks the calling thread only, until the device can take
  it, then starts it and answers (a blocking `write(2)`'s way; the kernel keeps running).
- `stop` on a device also ends, with `ESTOPPED`-like failure (`nil, "stopped", "ECANCELED"`), every
  thread blocked waiting to give that device a command: a stop stops the plan a program's threads
  were feeding it.
- A device's events go to every file open on it (the user's): devfs takes them as they come and
  gives each file its own copy, so a script and a `cat` each see them all. Within one file (a
  process's threads), whoever reads first.
- A command blocked on a device that's gone fails `ENODEV` (the bus read again).

### Layer 2: `lib/devices.lua`

- A device's methods answer as their ioctls do (blocking as above). `devices.sync(dev)` waits until
  its queue is empty and answers `true`; how commands went is in its events. (Changed after the
  build, the user's, 2026-10-29: the build had `devices.ended(dev, method)`, mine, not the user's,
  waiting for one method's end; the user's design had a sync, and every buffered device has a free
  `sync` method now, as the sound card's.)

### Failures

One shape a why (the user's, 2026-11-04): a word and its own named fields, every one always there,
built by that why's builder only (`Failure` for a refusal, `false, {why, ...}`; `EventQueue` for an
event, its fields flat). `held`, `busy` (`id`), `fault` (`condition`, `part`, `message`: `missing` `legs`, `thrusters`,
`power`, `robotics`...), `stopped`... For every device.

Being made one shape (the user's, 2026-11-03): a why is one word, exactly, and what it's about
comes in named fields beside it, the same fields wherever it's said. Done so far: `blocked`
(`name`, the block's registry id, `""` when no one block can be named, never nil; `face`, the side of what moved
that met it, in the device's terms: a robot's own, a field holder's frame, a piston's the world's),
said only in an event (a piston's too: its push ends in its event; its cable port's side is
blocked by its cable), with `call = {args, progress}`; `stopped` likewise (always a method's end,
with its `call`), and `drifted` (a positional command off its spot, with its `drift` and `call`); a walk's step up or drop it can't take, and an elevation it couldn't reach,
are blocked too (by the step's block, by air, by the block under it or the air over it), their
counts gone, in the `/dev` text as words,
`-` for a missing one. Every other reason has the same shape.

### Robotics

- **Commands run from the plan**: where the last command left it (whole blocks, a right angle). A
  positional command first returns to the plan when the golem has drifted (a shove in the air);
  relative moves are measured from the plan. A blocked walk ends on the last block's middle it
  reached, and that's the plan then (its own command put it there: not drift).
- `walk()` / `fly()` with no arguments return to the plan (`fly()` from its legs: takes off and
  holds where it is). `hover` goes.
- `position()` is a command (it waits behind the one running) and answers the plan. `get()` (free,
  live): its state, its real position, its drift, legs, pathfinding.
- `stop()` (free): the active command ends `stopped`; the golem halts at once where it is (no
  centering), and `stop` answers its real position, `{forward, right, up, heading}`, in its call
  (it's done at once, so no event: a build decision). The next command goes on from exactly where it
  stopped, on its legs as in the air, its heading the nearest right angle (the user's, 2026-10-29:
  a stop squares nothing; every move must end squared, within a 4096th, else `bad_argument`, so
  the rest of a stopped move does). Before the code review (2026-10-28) it went on from where the
  stopped command began, so a scan after stopping a walk walked it all the way back; after it, on
  its legs, from the block it was nearest. A command under way at a save goes on after the load,
given again as it was (the user's, 2026-11-04); `interrupted` is the fallback.
- A fall on its legs it didn't ask for (a block gone from under it) isn't drift: a `falling`
  notice as it begins (the user's, 2026-10-29), its flights taken meanwhile (a tier 2 catches
  itself, its legs dropped; `stop()` then `fly()` catches it where it is), else it's busy while it
  falls, and its landing's notice (`why = "fall"`, `drift`, `below`) ends a wait. Where its last command left it stays (the
  user's, 2026-11-03: only a stop moves it; a robot digging down calls `stop()` where it lands).
- No way back of its own (the user's, 2026-11-03): shoved (a piston shoves it on its legs too, the
  user's, 2026-10-29), it says so and stays where it was put; a program corrects it (`walk()`,
  `fly()`) or takes where it is (`stop()`). Positional commands act where its last command left
  it, always: off that spot, one answering at once fails `drifted`, one over time ends `drifted`.
- What no program asked for is one event, a notice (the user's, 2026-10-29): `{event = "notice",
  ...}`: `why = "shove"` (its drift: `{forward, right, up, heading}`), `why = "fall"` (its drift, the block
  `below`; as it begins and as it lands), and `why = "held"` (its `id` the holding field's, `""` once
  let go). (The build had them as events of their own, the
  way back's as `return`, `ok` or why.)
- Held in a field (any field, its own too): its robotics freezes, and only its robotics (the user's,
  2026-10-29: a crafting card's craft under way goes on; the card's commands wait, the robot being their actor): the active command pauses, new
  commands over time are taken and wait in stasis till it's let go (the user's, 2026-11-04), ones
  at once are refused `held` (mcos: blocked until it's let go), `stop` still works (ends the
  paused or waiting command); a `held` notice as it's taken and as it's let go. The field's carry moves its origin with it, so
  `position()` reads the same after (the kidnapped robot: re-localize with a fix and
  `setPosition`). No tools in a field (in the air they work, as a player's off the ground: the user's,
  2026-10-29, lifting the legs' design's rule), so a job up a cliff carried in its field is set
  down to cut (the tree job, built so). `get` stays free while held: a program follows the carry with it.
- The crafting card's commands wait for its robot's (busy while the robot is); in a case they fail
  `no robotics`. (Changed after the build, the user's, 2026-10-28: a craft's start costs the robot
  nothing, the craft is the card's own work, a tick a craft, its `stop` the card's own; the build's
  first form had `craft` keep the robot busy, a robot crafting with one card at a time.)
- Events are named after their methods (today's `arrived`, `turned`, `broke`... go).

### The others

- **Energy field card:** `capture`, `move` and `release` are commands; `move` ends once arrived or
  blocked (`blocked`, its `name` and `face`); `scan`, `get`, `pull` and `stop` are free (a stop ends
  a move under way, `stopped`, holding on: to let go at once, stop, then release). A capture outlives the process that made it.
- **Redstone card:** `set` is a command, ending once applied in the world (at its next tick: at most
  one change a tick), its event carrying every face (`result`); `get` is a command (it sees a `set`
  before it). Its own changes raise no per-face news; the world's still do.
- **Robotic piston:** `push`, `extend`, `retract` are commands, each ending once its arm has moved.
- **Sensors** (motion, audio): positions relative to their computer: `forward, right, up` (a robot's
  own frame; a case's front and right as `Face` names them), as the field card's are.

## The build

Each step lands with its tests (a bug's seen failing first), the manual and AGENTS.md, and passes
`./gradlew testAll` before its commit.

- [x] **1. The board:** `Buffered` (free methods, active, busy), completion events, `busy` and
  `held` refusals in the board's call. Tests (a test buffered device).
- [x] **2. mcos:** a command blocks its thread while the device is busy; `stop` ends blocked
  submitters; events to every open file; `lib/devices.lua`'s `ended`. Tests, among them (the
  user's): one thread running a series of blocking commands on a buffered device while another
  thread of the same process makes progress meanwhile (it isn't held up by the first's waits).
- [x] **3. The redstone card and the piston.**
- [x] **4. The energy field card.**
- [x] **5. Robotics and the crafting card:** one command at a time, the plan, drift, `stop`, stasis,
  the field's carry, events by method, `hover` gone, dry strings; its driver; the golem's tests;
  and (the user's) a thread walking a robot through a series of blocking commands while another
  thread makes progress.
- [x] **6. Sensors relative to their computer.**
- [x] **7. Dry failure strings** for every device, and the tests that read them.
- [x] **8. The manual** (devices, concepts, tutorials, examples, the three layers), AGENTS.md's
  decisions.
- [x] **9. A deep code review** by a reviewer who didn't write it (a subagent given this spec and
  the diff: blocked threads that never wake, lost events, races between threads and devices, a
  command that runs twice or never, what new players will find confusing), and its findings fixed.
- [x] **10. The report** to the user (a review page, not committed: https://claude.ai/artifact/8N5pNi4MVZykTLioJgFroh).
