# Buffered devices

The design, the user's (2026-10-28). **A device that acts over time runs one command at a time; the next
waits its turn in mcos, never in the device.** In the user's words: "buffered, buffer 1"; "if more work needs to be queued,
that's why the user should use threads". How a program reads what a command gives is `QUEUES.md`; the
failures' shapes are in `AGENTS.md` and their words in `FIELDS.md`.

## Kinds

- A **buffered** device (`Buffered`, a Java interface) runs at most one command at a time: robotics, the
  crafting card, the energy field card, the redstone card, the robotic piston, the piston card. Every other device is
  **direct**. The sound and internet cards are direct: streams with their own flow control.
- A buffered device's methods are **commands**, except those it names **free** (`Buffered.free`: a live
  `get`, `stop`, `sync`): a free method answers at once, always.
- A command is **active** from its start until it ends. One done at once (a `use`, a `setPathfinding`, a
  reading like `position`) ends as it starts, and answers in its call.

## The board

- A command to an idle device starts and answers at once: a reading its answer, one over time its number.
- One that runs over time ends in its **result**, in the device's `actions` queue, named after its method:
  `{event = "walk", action, ok = true}`, or `ok = false`, its `why`, that why's fields, and `call`.
- A command while another is active is refused with `busy`, doing nothing; it names the device and the
  queue whose news ends the wait. With `actions` full, the next is refused, `limit {of = "actions"}`.
- There's no command queue, no tags and no fault state: a command's failure ends that command only.
- `stop` ends the active command, `stopped`. `sync` says whether the device is idle.

## mcos

- **An ioctl waits** (the user's, 2027-01-01: as Linux's do, a file's setting, on by default): a command its device can't take
  yet (busy, held, its results' queue full) until it can, then it starts it and answers; `next` for an item; `sync` until
  the device is idle, taking no results. Each blocks the calling thread only. The `devices` library's calls are
  those ioctls, and a line written to a method's file in `/sys` waits the same way.
- **On a file set `O_NONBLOCK`** a command that can't be taken is `nil, why, "EBUSY", failure`, and `next` and `sync` are
  `EAGAIN`. `sys.poll`'s `OUT` is true once the device can take a command (idle, and so is the one it was refused for).
- A `stop` is the device's method as any: it ends what the device is doing, and a command waiting its turn, which
  the device doesn't know of, goes once it's free.
- A command waiting on a device that goes fails `ENODEV`.

## The devices

- **Robotics:** each command goes from where the last one left it. A positional command off that spot is
  refused, or ends, `drifted`. In a field it's in stasis: the active command pauses, a walk, a flight, a turn or a
  landing is taken and waits, and any other command is refused `held`. Falling, it's busy, and only a tier 2's `fly` and `flyTo` are
  taken. A command under way at a save goes on after the load.
- **Crafting card:** its commands come after its robot's, so it's busy while the robot is. A craft's start
  costs the robot nothing; the craft is the card's own, and so is its `stop`.
- **Energy field card:** `capture`, `move`, `moveTo` and `release` are commands; `scan`, `get` and `stop` are free. A
  `stop` ends a move where it is, holding on. A capture outlives the process that made it.
- **Redstone card:** `set` ends once the world has it, its result every face; `get` is a command, so it
  sees a `set` given before it.
- **Robotic piston, piston card:** `push`, `extend` and `retract` each end once the arm has moved. The card's come after
  its robot's, as the crafting card's do; the robot is free while an arm moves.
