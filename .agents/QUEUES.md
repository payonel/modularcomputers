# Device queues: the design and its build

The design, worked out with the user (2026-12-30). Everything a device gives a program waits in a
**named queue** of that device, and each queue is **lossless** or lossy, never a mix. One call reads
any of them, one call waits for any of them, and one call says what they are and how full. It
replaces a mixed queue a device, read through a method each device named its own way (`pull`,
`receive`, `changes`, `read`, `response`).

What the user decided is stated plainly. **What I filled in is marked _(mine)_**, so it can be
found and changed. The tasks are at the end.

## Words

- A **queue** is told apart by `lossless` (`true` or `false`), never by its name or by what's in it.
- An **id** is what names a source: a device's id or slot path, `"bus"`, `"console"`, or a handle.
- An **action** is a method that starts something and ends later (`walk`, `set`, `craft`). Its
  **result** is the item that says how it went.
- `capacity` is a queue's room, `used` what's in the device, `max` the word in a refusal.
- `board.*` is the machine's; `sys.*` is mcos's. A snippet always says which.

## The board

### Queues

- **`lossless = true`: nothing in it is ever thrown away.** It refuses when `used == capacity`, and
  that's the whole rule: whoever would add an item to it is refused. A call that adds nothing
  (`position`, `stop`, `get`, `sync`) is never refused for it.
- **`lossless = false` (lossy): the oldest goes, whatever it is,** and the next item says how many
  went (`lost`; left out when none did).
- What a program asked for goes in a lossless queue. What the world does (a shove, a fall, a
  redstone face changing, a sighting) goes in a lossy one, as no program controls how much of it
  comes. A log of what a program was already answered is lossy too.
- One action runs at a time on a device (`busy`), so room as an action starts is room as it ends. No
  place is reserved.

| Device | Queue | Lossless | Holds |
|---|---|---|---|
| robotics | `actions` | yes | results: walk, walkTo, fly, flyTo, turn, land, swing |
| | `events` | no | notices: shove, fall, held, its way blocked |
| redstone card | `actions` | yes | results: set |
| | `events` | no | a face the world changed |
| energy field card | `actions` | yes | results: move |
| | `events` | no | notices: what it held lost, out of reach, no power |
| crafting card | `actions` | yes | results: craft |
| robotic piston | `actions` | yes | results: push, extend, retract (its file's text, a line each) |
| motion, audio, weather sensors, charging pad | `events` | no | what they saw |
| disk | `events` | no | changes to its files or bytes |
| operator, internet card | `events` | no | a log: each command run, each request finished |
| network card | `events` | no | a log: its traffic |
| | `data` | yes | frames that came (a full card refuses the sender) |
| sound card | `events` | no | how full its buffer is, `{event = "buffer", used, capacity}`: only the last (see below) |
| terminal, `"console"` | `data` | no | bytes typed (a key with no room is dropped, with a beep) |
| `"bus"` | `events` | no | `{event = "joined"` or `"left", id, type}` |
| an internet request's handle | `head` | yes | one item, `{status, message, headers}` |
| | `body` | yes | bytes (a full one pauses the download) |

A device with nothing to give (an EEPROM) has no queues.

### `board.queues(id)`

```lua
board.queues(robot)
-- {actions = {lossless = true,  capacity = 512, used = 0, prefetched = 0, doc = "..."},
--  events  = {lossless = false, capacity = 512, used = 3, prefetched = 1, doc = "..."}}
```

- `used` is only what's still in the device: how close it is to refusing or losing. `prefetched` is
  what the firmware has already moved into the computer's memory, where nothing can drop it.
- `capacity` is a setting (`device.ring_depth`), so programs read it and never assume it.
- A byte queue counts bytes, the others items _(mine; a `unit` field was turned down for now, and is
  in PLAN.md)_. An id that isn't there answers nil, as `board.type` does _(mine)_.
- Moving items from a device to the computer's memory is the firmware's, by itself: as a wait is
  answered, for the queues the program has read, as much as the RAM tier gives room for (none with
  only tier 1).

### `board.read(id, queue[, n])`

- Never waits. `true, item`; `true, nil` when nothing's there; `false, {why, ...}` when it fails.
- One item at a time. A byte queue gives a string: all that's there, or up to `n` bytes, as
  `read(2)`.
- A queue the id hasn't got is `not_found {kind = "queue", value}`; a queue left out is a wrong
  argument, which raises as any wrong argument does _(mine: the two shapes the board already has)_.
- It replaces `pull`, `receive`, `changes`, a terminal's `read`, and the internet card's `read` and
  `response`. **One door:** none of them stays.
- A raw disk's `read(offset, n)` and an open file's `read(n)` are methods, not queues, and stay.

### `board.waitForInterrupt(seconds, ...)`

```lua
local woke = board.waitForInterrupt(nil, robot)                    -- any of its queues
local woke = board.waitForInterrupt(5, {robot, "actions"}, net)    -- one of them, or any of net's
if woke[robot] then
  for _, queue in ipairs(woke[robot]) do print(board.read(robot, queue)) end
end
```

- `seconds` nil: no limit. Each further argument is an id (any of its queues) or an array, `[1]` the
  id and the rest queue names.
- It answers `woke`, keyed by the id as the program named it: `woke[id]` is an array of the queues
  with something in them. `{}` when the time ran out.
- An id that isn't there, or leaves while it waits, ends the wait at once:
  `woke[id].missing == true`. To wait for a device to come, wait on `"bus"`.
- With no sources it's a sleep: `seconds`, or for ever.
- **Level-triggered**, as the board's interrupts are: a queue is ready while it has something unread.
  Which to read first is the program's choice.
- _(mine)_ `{id}` with no queue names, and a queue the device hasn't got, raise as wrong arguments.
- **Every interrupt is a queue's** (the user's, 2026-12-31): the sound card had one of its own, for room
  after a refused write and for having played out alike, and a program couldn't tell which (a write also
  cancelled another's wait for the end). Its `events` now says how full its buffer is, lossy and one
  deep: as it goes from above half to half or below, and as it runs out. _(mine)_ `reset` and a new
  format, which empty it, say so too; the card saves its format, what's queued and its event, so a
  program waiting on it goes on after a load.
- _(mine)_ The same id named twice is one entry, its queues together.

### `seq` and `action`

- Each device has **one counter for everything on it**. An action's start takes a number, which its
  call answers (`true, seq`, where it answered `true, true`), and so does every item in every queue
  of its (a byte queue has no items).
- A result also has `action`, the number its call answered:

```lua
local _, action = board.invoke(robot, "walk", 3)               -- 42
{seq = 43, event = "notice", why = "shove", drift = {...}}     -- in events
{seq = 44, event = "walk", action = 42, ok = true}             -- in actions
```

- Compare by order: `result.action >= action` means yours has ended. Gaps are normal. 64 bits: it
  never wraps.
- It goes back to zero when the computer boots (the first is 1). A world saved and loaded isn't a
  boot: it goes on.
- _(mine)_ An action given again by the device itself (one waiting while a field held the robot, one
  under way at a save) keeps its number.
- _(mine)_ A request's `head` takes its number from its card; `"bus"` has its own counter.

### Refusals

- `busy` and `held` also name the queue whose news ends the wait: `{why = "busy", id, queue =
  "actions"}`, `{why = "held", id, queue = "events"}`. _(mine)_ A robot that's falling is `busy` with
  `queue = "events"`, as its landing is a notice, and no result.
- A full lossless queue: `{why = "limit", of = <the queue>, max = <its capacity>}`: `actions` for the
  next action, `data` for a frame's sender. _(mine)_ A frame too long for a card is `of = "frame"`, so a
  kernel that tries again when a card is full doesn't try that one for ever.
- `sync` stays as it is: `true, true` once the device is idle, else `true, false`.

### Handles

- The internet card's `request` answers a **handle**, as a disk's `open` does, not a number. A
  handle works wherever an id does.

```lua
local _, page = board.invoke(net, "request", "https://example.com")
board.waitForInterrupt(nil, {page, "head"})
local _, head = board.read(page, "head")          -- {seq, status, message, headers}
local _, bytes = board.read(page, "body", 4096)   -- "" at its end; nil: nothing yet
board.invoke(page, "close")
```

- A request that fails makes both queues ready, and reading either says why: `body` first gives the
  bytes that came.
- A download isn't kept across a world save. After a load its handle is dead: its reads fail
  `network {reason = "connection_lost"}`, _(mine)_ and the card's log has its end, saying the same.
- _(mine)_ `head` read a second time is `bad_state {of = "head", value = "read", expected =
  "unread"}`: nothing will ever come, so a wait for it would never end.
- _(mine)_ A closed handle is `missing` to a wait, and `bad_state` (closed) to a read.
- _(mine)_ `queues`, `waitForInterrupt` and `read` on a handle always go to the server: nothing of a
  handle's is prefetched.

### The rest

- **`board.ring(id, queue, size)`** takes the queue too. _(mine)_ A queue the device hasn't got raises.
- _(mine)_ A terminal's `data` holds 1024 bytes; its queue used to count keys (256).
- _(mine)_ A wait's source names at most 16 queues (a bound on what a program makes the host look at).
- _(mine)_ A request's `body` stays ready once at its end (`""`), and after a failure, so no wait for it
  can sleep for ever.
- _(mine)_ A part swapped for another in the same slot is `left`, then `joined`.
- _(mine)_ `lost` is said by the first item after the gap, where the loss was.
- **A device taken off the bus loses what it held,** results too. The program hears `missing`.
- _(mine)_ **A computer unloaded isn't gone:** its program is saved, so a device still loaded beside it (a
  piston over a chunk's edge) keeps its queues for it, and what the program asked of it goes on, its
  result and notices going in (`Device.suspend`, `kept`). Keys, frames and sightings meanwhile don't: a
  device takes the world's data only while a program runs. It's kept for that computer alone (the
  user's, 2026-12-31): a device taken by another board's bus than its last starts over (`LastBus`).
- _(mine)_ **What a program makes up is bounded**, as the server holds it: an id and a queue's name are at
  most 256 bytes; a result's `call.args` keep the first 1 KiB, a log's URL or command the first 2 KiB;
  a call's arguments past the computer's RAM are refused, `limit {of = "arguments", max = <its bytes>}`.
- **`"bus"` over a load** _(mine)_: what the computer last knew is saved with it, and devices that
  came or went meanwhile are told as `joined` and `left`. `board.list()` no longer clears anything.
- Several threads or programs giving actions to one device: allowed, their order never promised.

## mcos

### What a file gets

mcos goes **only by a queue's `lossless`**, never by its name. Every file open for reading on a
device has a bounded pipe a queue, and everything is copied to all of them.

| `lossless` | A reader's pipe is full | No readers |
|---|---|---|
| `true` | mcos stops reading that queue until there's room | read and dropped at once |
| `false` | that reader's oldest goes, counted in its next item's `lost` | left in the device |

- So with a lossless queue one reader can hold another up, as `tee` does: its pipe fills, the
  device's queue fills, and the next action waits, whoever gives it, till that reader reads or
  closes. That's what lossless means. mcos never makes a lossless queue lossy.
- `lost` in mcos is one number: what the device lost and what the file's own pipe did. The manual
  says so.
- A lossy queue is taken when a reader asks, so a busy sensor doesn't wake the computer and a program
  that sleeps has the device's whole capacity. A lossless one is taken as it comes.
- **A file opened only to write is no reader:** no pipes, and it never holds anyone up.
- A file reads from its open on, never a backlog.
- Closing a file while its action runs: the action goes on, and its result goes to whoever else
  reads, or nowhere (`echo "walk 3" > /dev/robotics0`).

### A device file's own ioctls

```lua
local fd = sys.open("/dev/robotics0")
local action = sys.ioctl(fd, "walk", 3)           -- its number
local done = sys.ioctl(fd, "read", "actions")     -- waits for the next result, shoves or not
local next = sys.ioctl(fd, "read")                -- the next item of any queue, in seq order
sys.ioctl(fd, "listen", "events")                 -- only events from now on
```

- **`read([queue[, n]])` waits** until there's an item. A byte queue must be named and takes a size.
- **`listen([queue, ...])`** says which queues the file has pipes for (evdev's `EVIOCSMASK`); every
  one by default. _(mine)_ With no names, every one again; what a dropped queue's pipe held goes.
- A program that gives actions on a file it could read, and never reads their results, ends up
  waiting on itself, unless its file listens only to `events` or is open only to write.
- _(mine)_ **They're the kernel's, beside the device's methods,** and only one name meets a
  device's: a raw disk's `read(offset, n)`. The first argument tells them apart: a number is the
  disk's.
- _(mine)_ `read` or `listen` on a file open only to write is `EBADF`, as `read(2)`. A queue the
  device hasn't got is `EINVAL`, a byte queue not named too.
- _(mine)_ **`sys.poll`: `PRI` while a queue the file listens to has something.** Before `listen`
  I had proposed `PRI` for the lossy ones only; with it a program picks for itself, and can also wait
  for a result with a time limit. Text files keep `IN` as it is.
- _(mine)_ Order across queues is by `seq` among what has come: a queue held back by another reader's
  full pipe isn't waited for.

### Handles are files

- **An answer that's a handle belongs to the program that called, and becomes a new fd of it** (as
  KVM's `KVM_CREATE_VM`): no code for the internet card, and the drivers' `opens` table goes.
- `sys.close(page)`, or the program's end, closes it. Its queues are its file's alone. _(mine)_ It
  has `read`, its own methods as ioctls, and `sys.poll`; `sys.read` and `sys.write` on it are
  `EINVAL`, as on a KVM fd. Its queues are read straight from the handle, with no pipe between, as it
  has one reader.

### The rest

- _(mine)_ A device with a state keeps it as its text: `cat /dev/robotics0` shows what the robot is
  doing and where, as before, and its results and notices are read with the ioctls. `cat /dev/internet0` shows the
  card's log, a line a finished request of any program, never a download. `/dev/network0` shows the
  traffic.
- _(mine)_ `cat` from the start again (a seek to 0) drops a file's lossy items, never its lossless ones.
- _(mine)_ A network card's `data` isn't its file's to read (`EINVAL`): the kernel alone reads it.
- _(mine)_ The robotic piston's file opens for writing alone (`"w"`), to give it moves and read no
  results; it takes no text (`EINVAL`).
- _(mine)_ `sys.devices()` lists no queues: `/sys` does.
- _(mine)_ A read that fails for its device's reason is `EIO` with the failure beside it, a call that
  asks for what can't be (`bad_state`, an unknown queue) `EINVAL`.
- `dmesg` shows nothing a device gives (the user's, 2026-12-31, as Linux's; it showed every item): `evtest` does.
- **`evtest [device]`** (the user's, 2026-12-31) prints what any device's queues give, a line an item, in `seq`
  order; at `/dev/tty`, each key going down, repeating and up (the user's: the kitty keyboard protocol's flags 27, pushed while
  it runs). _(mine)_ `-a` prints the bytes a program gets by default, as `showkey -a`. Linux's is for input devices only. _(mine)_ It ends when nobody reads its output
  (as `tail -f`), and lists the devices when none is named (as Linux's does). _(mine)_ `/dev/dsp` opens only to read, so
  that a sound card can be watched: it gives its events and leaves its format and sound alone (it was `EACCES`).
- _(mine)_ **A device gone and back:** a file on it polls `HUP` while it's gone, and its calls fail; what
  waited on it (an action held up by a full queue, a read) ends. Back, the same open file goes on: what
  it hadn't read yet comes first, though the device's `seq` began again.
- _(mine)_ What a program leaves unread in a file it's closing doesn't hold up that file's own last line.
- _(mine)_ The bus's `events` are looked at each pass of the scheduler, so a program that never waits
  doesn't keep the kernel from seeing devices come and go.
- _(mine)_ An ioctl given a function, a thread or a userdata is `EINVAL`: no device takes one.
- Sockets keep their own bounded buffers: the kernel's network module is the one reader of a card's
  `data`.
- An action on a busy device still waits its turn, as before.
- _(mine)_ `/sys/class/<kind>/<device>/queues/<queue>/` has `lossless`, `capacity`, `used` and `doc`,
  a file each (as Linux's `/sys/class/net/eth0/queues/`).
- _(mine)_ `lib/devices.lua`: a device's `read` and `listen` are called as its methods are;
  `devices.event(dev, seconds)` stays, the next item with a time limit.

## Checked against the discussion

Approved, 2026-12-30, after reading the last part of the discussion again. Ideas that were set aside,
so they aren't built by mistake: a result slot, `board.result`, `sync(seq)`, results only for the
file that asked, a buffer shared by all readers, first reader wins, mcos dropping the oldest result,
events and results in one queue with separate limits, `max` or `size` for `capacity`, waiting on a
method's name.

## The build

- [x] **1. The queue classes** (Java): a lossless and a lossy one, a device's set of them with its one
  counter, `seq` and `action`, their saving. Every device moved onto them.
- [x] **2. The board**: `queues`, `read`, `waitForInterrupt`, `ring`, refusals naming their queue,
  `"bus"`'s events, handles as ids. The Java program runner too.
- [x] **3. The firmware**: an inbox and rings a queue, `prefetched`, waits by queue, a plain sleep.
- [x] **4. The internet card's requests** as handles, dead after a load.
- [x] **5. mcos's kernel**: waits by queue, hot-plug from the bus's events, `devfs` pipes, `read`,
  `listen`, handles as files, `net`, `inotify`, `tty`, `sysfs`.
- [x] **6. mcos's libraries, drivers, programs and examples.**
- [x] **7. Tests**: every existing one moved over, and new ones for each rule above.
- [x] **8. The pages**: the manual, man pages, AGENTS.md, FIELDS.md, BUFFERED.md, ISSUES.md, PLAN.md.
- [x] **9. A review for gaps**, with a test for each found; then every test, a commit, a push.
