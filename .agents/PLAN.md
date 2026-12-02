# The plan: what isn't built yet

Ideas the user has given, each with the user's reasons where they gave them. `AGENTS.md` describes
the code as it is; this file is what isn't built; a question about one that's still open (a pending
decision) is in `.agents/ISSUES.md`. Keep it short:

- **When an item is built, take it out** in the same commit; if its design had a reason the code
  doesn't show, it goes in `AGENTS.md`'s decisions.
- **No history:** no "done" list, no "built on" notes, no record of how a decision was reached (git
  has it).
- **An item is a few lines:** what it is, and why (the user's words when they gave them).
- **When a change touches an area, read its items here** and drop or update the ones it settles or
  makes wrong.
- **Something the user turned down stays only if it's likely to come up again**, as a short "not
  wanted" note, so it isn't proposed twice.

## Hardware and blocks

- **Mains power:** a real supply, with the UPS batteries as a backup that takes over when it drops.
- **CPU status dots:** the 4 dots left of the CPU socket only light when a CPU is in; a place for
  more status later.
- **Narrow windows:** the bus order panel is hidden below about 382 GUI units; maybe a toggle or a
  smaller layout.
- **Resizes, what's left:** readline, `less` and `edit` don't redraw on SIGWINCH yet (they see a
  new size at their next line or start); a terminal doesn't report its own size changes (the
  device-reporting rule: today the kernel hears only through `TIOCSWINSZ`, as on a serial line;
  xterm's in-band resize reports, mode 2048, are a way); a 160-column row is ~1.1 KB to send
  (colors per cell), so a full redraw at 160×50 is ~56 KB: run-length colors if it matters.
- **Sixel, what's left:** pictures aren't kept in the scrollback (it's text) or on the main screen
  behind the alternate one; DECSDM draws at the cursor, not xterm's top left; no `img2sixel`-like
  tool yet (pictures are made by programs).
- **Multiblock screens that grow** (user idea, undecided): neighboring screens merging into one
  bigger display.
- **The gear-box tab, next** (user, 2026-10-20): on every block's GUI, a right-side tab (a gear-box
  icon) showing the block's device type ("tier 3 case", "tier 1 screen"), its device id (or
  "not assigned"), and a wireframe of the block with a faint render of the world around it, where
  clicking a side opens or closes its cable port (`CablePorts`, which every cabled block entity is to
  hold; none does yet).
- **Bundled redstone, later** (user, 2026-10-20): a face reading one of the 16 colors of a bundled
  input (Ender IO's conduit on NeoForge, or a bundled cable of ours), maybe as a tier 2 redstone
  card. No Fabric mod carries bundled signals on 26.x (RSWires stopped at 1.18.2). (A redstone
  terminal block was built and dropped, 2026-10-21: the user went back to the card.)
- **Motion sensor, tier 2 maybe** (user, 2026-10-21): finer motion (fluids, drops) and filters (by
  mob); tier 1 has no settings.
- **The Sound Card, phase 2 (user, 2026-10-24): MIDI-style notes,** an instrument, a note, its loudness, on and off:
  the instruments Minecraft's note block sounds, pitched to the note, played on each player's game
  (little data); General MIDI on a card with sampled instruments is the real model; an mcos player
  for `.mid` files.
- **The Disk Station:** not wanted (user): ejecting disks (out of a face, into a container) and choosing an eject
  face; its slot drawn on the block didn't read as a disk's way out.
- **What a block holds, shown on it** (user): a miniature of each thing in a block's slots, drawn
  on the block in the world (the Disk Station's disks), on every block that holds objects, maybe
  even the case (its parts).
- **Beep codes:** audible boot errors for headless machines.
- **Monospace bitmap font:** text uses Minecraft's proportional font, centered per cell.

- **A handheld scanner** (user idea, 2026-10-26, undecided): an item a player carries, with no CPU,
  a device of a computer's bus out in the field (as a Bluetooth barcode scanner is a host's input
  device): what the player scans with it (a block, a creature, what a container holds) goes back to
  the computer as the device's event.
  It could also read a machine's state (the user's, 2026-10-26): why an aborted computer stopped (its
  board's last shutdown record: power lost, its CPU or RAM changed, its program's error and stack),
  without powering it on, as a technician's probe reads a dead board.

## Robots: the bot golem, then drones

- **A GPS card** (the user's, 2026-10-26: players may work in world coordinates if they choose):
  a card that gives where it is in the world, data only, never coupled to the robotics device (no
  method added to it, no talking to it). A program uses its numbers, optionally, with the robotics
  device's `setPosition(forward, right, up, heading)` (where it is, from its origin) to put its
  position in the world's frame.
- **Beacon positioning, a primary use case** (the user's, 2026-10-26; the GPS card only makes it
  simpler): fixed computers with WLAN cards as beacons, each knowing its place in a shared frame,
  and a golem working out its own from the distances their frames carry (trilateration, as GPS
  itself does), then `setPosition` with it, so every golem agrees on one frame and a target sent
  over the network is the same block to all. Distances are already from block to block (a card's
  place is its block), rounded to 0.1 m: whole-block fixes come out exact for beacons spread well
  apart, rounding worse far off (a check with numbers, then a test, before it's documented as a
  tutorial). It measures from its plan exactly: `walk()` or `fly()` with no arguments (below) puts
  it back on its block's middle at a right angle, and its tag says when.
- **The board's own log, behind a warning triangle** (the user's, 2026-10-26; a BMC's event log and
  console, apart from the OS): an aborted computer's why is otherwise readable only after a boot that
  works (or with the scanner), so one that can't boot (no RAM) shows only its blinking light. A
  triangle in the case view's button column, lit amber after an abort, opens a small read-only
  terminal the firmware writes (each abort's cause and message, a crash's error and stack): not a
  bus device, never written by user programs.
- **Buffered devices, ideas kept from the tags-and-queues design** (its spec: `.agents/BUFFERED.md`):
  a deep command queue with pipelining, if a real need shows up; a fail-fast mode for careful
  scripts (a CNC's alarm), off by default (the user: a robot that sticks on the first failure looks
  broken to a new player).
- **Golem upgrades, later** (the user's, 2026-11-14), each lifting a limit the golem has for now:
  - **Through fire and other fluids:** lava, fire and every fluid but water stop its moves and its
    pathfinding today (water it walks through, sinking); an upgrade could let it through.
  - **A chunk loader:** a walk into chunks not loaded is blocked (it sees nothing there, the
    pathfinder no floor); an upgrade could keep its chunks loaded as it goes.
  - **Maze solving through world scanning:** pathfinding goes direct (the Bug2 kind: round what's in
    its way, back onto its line within the pathfinding range, else blocked) and solves no mazes. With
    scanning upgrades a program could map the world and solve them itself: a user's problem.
- **The bot golem** (user design, 2026-10-24), next to build: an entity a block in size, an iron
  golem's look, walking as fast as a player. Its GUI is a case's (CPU, RAM, EEPROM, disk, battery,
  cards: none soldered) in the golem's own art, and it holds only a tier 1 screen. One slot holds a
  soldered **robotics device**, `/dev/robotics0`, the only way it moves: it never acts on its own.
  It walks to targets relative to itself with the game's pathfinder (turn, stop; its interrupt says
  arrived or blocked), and much more later. It knows nothing of where it is: a GPS card later.
  Creative only until the assembly; a broken one may spawn in the world's ruins.
- **The charging pad:** a golem on it charges (little green glowing particles around it while it
  does); power as other devices': its own battery slot, a buffer, and power over a cable from a bus
  when there is one. Swapping the golem's battery works too.
- **The Advanced Robotics Assembly:** builds robots; a 3x3 crafting area and output slots in its
  GUI; animated (little arms moving little parts, lasers). Its recipes need parts not designed yet.
- **Drones are golems without legs** (the user's idea): the same machine and robotics device,
  flying instead of walking; maybe more of it soldered (hard-printed).

### The golem's hands, crafting, fields and flight (user design, 2026-10-24), building in stages

1. **Robotics, no cards** (built): a scan of the six spaces round it at once (air, block, fluid, entity,
   detailed: a block's state, a fluid's level, a container's size), relative to itself; one item in
   hand (placed in its GUI): place blocks, use tools (an axe, a pickaxe: breaking takes a player's
   time), interact (buttons, doors, levers); a container in front: put the hand's items in, take
   them out. On its legs it presses pressure plates.
2. **The crafting card** (built), in any computer: storage (a 3x3 crafting grid, the rest storage), its
   own tab on the right of the computer's GUI (a tab button each card), where a player crafts by
   hand; its API needs robotics (a case's calls fail, "no robotics": its Shift details say so), and a
   craft starts after its robot's moves, costing the robot nothing, and is the card's own work (a
   tick; cards craft side by side, the robot free); the output goes
   to storage, no room: the craft fails; it picks items up from the world and drops them, moves them to and from the hand and
   containers. With one in, a tiny chest on its back, partly sunk in its frame.
   **Still to come: timed recipes** (the user's, 2026-10-28), when a mod's recipe has a time of its
   own: the card's craft (its own work already, its robot free) lasts that time instead of a tick.
   Maybe an animation on the chest on its back while one runs. The hint says nothing of what runs
   side by side (the user's: it only confuses).
3. **The energy field card** (built) (any computer): suspends a creature or an item in a translucent blue
   sphere; held, it falls in place and can't act, move, attack or react (a creeper doesn't blow);
   the field moves, and what it holds with it (lift a player to a higher floor). Never blocks (one
   day, maybe buttons).
4. **Legs** (built): robotics' `detachLegs`: without a field the golem falls over and powers off; inside its
   own field it flies, the field moved by its program, much faster than it walks, its legs left
   behind; `attachLegs` within a small distance of them: it goes to them and lands. In flight it
   still runs, crafts and acts, tools too (as a player off the ground: the user's, 2026-10-29),
   and presses no pressure plates. Power out or off in flight: the torso falls, an object in the world (hit: picked up;
   right-click: its GUI); torso over legs in a 2x2 grid makes the golem again.
5. **Mobs** (built): spiders (and skeletons riding them) fear golems; a flying golem scares chickens and
   cows (sheep don't care).
6. **A golem that knows north** (the user's, 2026-10-29: it may): `turn` takes `north`, `south`,
   `east`, `west` (built); still to come, its faces (`scan`, `use`, `swing`, its cards') taking the
   world's names through `Face` as every other device's do, its relative names its own (`Face`'s
   left and right are a block's own now, as a robot's). Robots would then be no exception to the
   Faces rule but for `up` and `down` being relative names too.

## Getting started in the world

- **The player's introduction** is the next discussion: advancements, archaeology loot, how the
  first photomask is found.
- Programs from ruins and traders (disks), and books with programs in them.
- The photomask gets a device API (programs start and watch its work).
- Saved for later (user): shulker shells for a robot with deep internal storage.

## The Lua CPU and the server

- **mcos's memory** (measured 2026-10-20; tier 1 is 1 MiB now, the user's call): it reaches its prompt
  in 492 KiB, and holds ~472 KiB there after full collections, mostly compiled code (~341 KB: sh 86,
  the kernel 70, its modules 88, io+ld 46, readline 27, fs 24). Levers left: stripping debug info
  (below); LungoLua's compiled size (about 1.4 times the C++ build's: ask the lua thread); the
  standard libraries shared read-only between processes (each copies string, table, math, utf8,
  coroutine and its own io/os closures); sh's parser restructured (one splitter for ; && || |, the
  lexer finding $( )'s end: ~10 KB, from studying OpenOS's); sh and readline needing only a few of
  fs.lua's functions. Measure with a throwaway probe that varies one stick's size freely (4 KiB
  steps), not by tier, and a temporary trace of each chunk the firmware compiles (its size, memory
  after) when the order matters (removed once measured: see git, 0be0dc8).
- **Stripping debug info from system code** (user, 2026-10-20): debug info is about 30% of compiled
  code (bytecode measured). Lua has no switch for it at compile time; only `string.dump(f, true)`
  strips, and loading that back takes bytecode mode, which the sandbox refuses (crafted bytecode
  escapes VMs). Plan: the firmware strips on request, from text only (compile, dump stripped, drop
  the full function and collect, load the VM's own bytecode back), so text stays the only way in.
  The kernel strips the system set (the boot path to the shell, or `/lib` and `/bin`, as a distro
  ships stripped binaries), user scripts keep their line numbers, and a boot option (`debug=1`)
  turns it off for chasing a system bug. Watch the compile's peak (drop the full function before
  reloading). Alternative to ask the lua thread about: a compile flag that never records it.
- **Server time across many computers:** each computer gets its own server time a tick, with no
  overall management; later, round robin which machines get time each tick, if many busy
  computers starve the tick.

## Other mods

- **Ender IO's conduits** (NeoForge): a conduit carrying our bus cable inside its bundles, as its own
  AE2 module carries ME cable (an ordinary NeoForge registry, `EnderIORegistries.CONDUIT_TYPE`; the
  bundle exposes a capability our cable walk would treat as cable), optional, loaded only when Ender
  IO is. Waits on Ender IO reaching 26.x (its main line is 1.21.1; a 26.2 port is in progress).

## mcos

- **A `/sys` tree:** a device's attributes as files, one each (sysfs's shape: `cat
  /sys/class/net/wlan0/strength`), beside the `/dev` file's methods; postponed (user, 2026-10-24).
  The REPL as a workbench for trying devices without writing a script.
- **A tty per terminal:** the boot option (`console=`) names one device; a tty, interrupt handler
  and shell per terminal isn't started yet.
- **Job control:** `jobs`, `fg`, `bg`, ^Z, SIGTTIN. Background jobs share the shell's group and
  ignore SIGINT, as sh without job control.
- **The shell's language:** `if`, `for`, `while`, `case`, functions, here-documents (user: maybe
  later).
- **rsh, rcp, what's left:** `rcp -p` (keeping times); a remote-to-remote `rcp`; readline doesn't
  redraw a line on SIGWINCH.
- **Networking, later:** a router between wired and wireless networks, raw frames for programs
  (Linux's packet sockets, for a `tcpdump`), a WLAN card's range as a setting (OC's strength, its
  power cost).
- `/proc`; a filesystem on raw disks; permissions and users; `os.date` (no real-time clock: the time
  is seconds since boot); a page cache.
- **Later, from the user's review of OpenOS (2026-10-19):**
  - `type -a`;
  - `install`, once loot software is worked out;
  - `sides`, with the redstone card's API;
  - profile, `.shrc` and motd;
  - maybe `label`, `primary`, `resolution`, `address`.
  - The internet card's commands (`wget`, `pastebin`) will be its device's API.
- **Not wanted** (user, 2026-10-19): `which` (it's `command -v`), `lshw`, `dmesg`,
  `useradd`/`userdel`, OpenOS's `transforms` and `event`/`keyboard` libraries.
- **Screens' look, ideas only** (user, 2026-10-24: not wanted now; unsure about scanlines): faint
  scanlines on the CRT tiers, a vignette (the glass darker toward its edges, a curved tube), a
  phosphor glow around text (costly on many block faces). The tiers' glass and whites are done.
