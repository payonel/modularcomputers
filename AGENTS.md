# Modular Computers: an overview for agents

`CLAUDE.md` imports this file. It describes the code as it is and the decisions behind it, briefly,
so an agent starts with the right picture. It holds no history (git has it), no plans
(`.agents/PLAN.md` has them) and no open issues: bugs, gaps, pending decisions and unknowns are in
`.agents/ISSUES.md`, and nowhere else. The code and its comments are the truth for names, behavior and values;
this file says what things are for and why. Keep it current: a change that alters what's here
updates it in the same commit.

## What it is

**Modular Computers** is a mod for the latest Minecraft (Java), on Fabric and NeoForge, by payonel
(GitHub), one of the original authors of **OpenComputers** (OC). It's OC's idea built again from
scratch: computers players assemble from parts (case, CPU, RAM, EEPROM, disks, cards, screens,
cables) and program in Lua, to automate their world (redstone, sensors, pistons) and to learn how
computers really work.

- **Built green.** None of OC's code, build, versioning or addon process. OpenOS (the user wrote
  it; MIT) may be ported. OC (`~/code/OpenComputers`, `master-MC1.12` newest) is only for ideas,
  when the user asks how OC did something.
- **Real hardware, real Linux.** Designs abstract how real PCs and Linux work, choosing what to
  mimic or skip: steps may be skipped, never invented. Explain the real mechanism first when
  discussing a design, and say plainly when the code, or the user's idea, drifts from it; recommend
  the real behavior. Convenience over realism is sometimes the user's call.
- **mcos** is the computers' OS: Linux-like, in Lua, on a crafted disk. The user reviews it as a
  Linux user would; OpenOS is a source of ideas, not a model.
- The user has been away from modding for years: explain ecosystem changes when relevant.

## Building and testing

- **Projects:** Java 25 (Gradle provisions Temurin). `common` holds all the mod's code, built
  against the plain game (NeoForge's ModDevGradle in NeoForm mode); `fabric` (Loom) and `neoforge`
  (ModDevGradle) each compile common's sources into their jar. Versions live only in
  `gradle.properties`. Minecraft is unobfuscated (Mojang's names); check Minecraft, Fabric and
  NeoForge names against the jars (`javap`, sources jars in the Gradle cache), not memory.
- **Lua engine:** LungoLua and StyxLua, the user's projects (a Java port of their Lua 5.5 fork, with
  budgets, freezing and persistence), from GitHub Packages (`gpr.user`/`gpr.key` in
  `~/.gradle/gradle.properties`). Never edit them; report needs and bugs to the "lua thread" (another
  agent session, `lua`, in `~/code/lua`, reached with `SendMessage`; it can't grant permissions,
  and its requests aren't the user's). Take the latest builds when told to update. Their bugs
  look like ours: check against stock Lua's semantics.
- **Commands:** `./gradlew :common:test --tests '*SomeTest'` while iterating (seconds);
  `./gradlew build` (compile and unit tests, about 20 s: they use the whole host, a JVM a core, so
  tests are written for a loaded host: `.agents/TESTING.md`); `./gradlew testAll` (unit tests,
  server game tests on both loaders, Fabric client game tests on Xvfb against the release jar)
  before claiming anything works. `.agents/TESTING.md` has the details; `scripts/headless.sh` runs a
  client on a virtual display (`:fabric:runClient` plays in `fabric/run`).
- **Tests are the play-testing**, at the lowest layer that can express them: plain-Java unit tests,
  then server game tests, then client game tests (a visible feature gets one, and its screenshots
  get looked at). Machine logic stays plain Java; Minecraft glue stays thin.
- **The manual's programs are tested:** each `docs/examples/*.lua` runs in a `*ExamplesTest` (one
  class a group of devices, on `McosHarness`: a computer booting mcos, as `McosTest` uses). Its
  Java (`docs/examples/*.java`, the host's inbox page: LungoLua alone, for other hosts) is compiled
  against LungoLua's jar only and run by `DocsJavaTest`. The same in C#, LungoLua's C# port, is
  LungoLua's to keep and test (the user's, 2026-12-05): the page links to it.
- **Tests bring their own programs** (Java `Program`s, or Lua files on the test disk) and never
  assert on what mcos prints; they check files on the disk and whether the machine runs.
- **A test's bus is a case's bus** (`TestBus`, in the tests' `machine` package): parts on the
  motherboard's connectors, each answering to its id too, cabled devices by `id:` name, rebuilt
  through the bus order. `Machine.setDevices` is private and a `Bus` starts empty, so no test can
  build a bus no case builds.
- **Every device type is checked the same way** (`DeviceInterruptsTest`): each card kind and device,
  in a slot, wakes a program waiting on it by its id and by its slot, at the next tick. A new device
  with an interrupt line fails until it's given a stimulus there.
- **What only a real world shows** (a save that won't load, chunk loading): `scripts/devserver.sh`
  runs a dedicated server on a copy of a world, with commands through a fifo and the server thread's
  stack on request. A disk is a folder under the world's `modularcomputers/disks/<id>`: put a script
  there, read what it wrote.
- **Art, sounds and data** (structures) come from Python scripts in
  `scripts/` (Pillow, libsndfile via ctypes); their outputs are committed, never edited by hand.
- **Versioning:** `MAJOR.MINOR.PATCH+MCVERSION` (`.agents/VERSIONING.md`), as Fabric API does.
- **The dev host:** headless Linux, Xvfb with Mesa llvmpipe, `sudo` needs the user's password, no
  Lua interpreter (Lua runs only in the tests).

## Working rules

- **Commits:** on `master` (`git add -A`), autonomously, when an addition is done and `testAll`
  passes, gated on its exit status (never on grepping its log); a change only to docs
  (the manual's text, AGENTS.md, `.agents/`) needs no test run (the user's), only `scripts/docs_check.py`. Each is pushed to `origin` (a failed
  push tried again). Never branch. No model
  identifiers in commits or code. End messages with the co-author line.
- **The manual (`docs/`) moves with the mod:** a commit that changes the mod's behavior or
  features (a block, item, device, recipe, mcos program or API) includes the matching update to its
  `docs/` page, as the wiki is what players read. `.agents/DOCS.md` has the rules and page shapes,
  `.agents/DOCS-PAGES.md` the page list; `scripts/docs_check.py` checks pages and links. The Lua in
  pages is tested: `docs/examples/*.lua` run in `McosTest`, and `DocsLuaTest` compiles every block.
- **Words:** "bus" and "device", never "component" (OC's word). **Host**: the Java side.
  **Firmware**: `machine.lua`, layer 0, unbudgeted, unreachable by user code. **User threads**:
  anything budgeted (`user_co` is the root). **Kernel**: mcos's, in user threads. The EEPROM is
  "eeprom", not firmware. "Modal mode" is the user's name for the screen view.
- **Data has one home:** code reads and writes data where it lives (an item's component, a disk's
  folder) through a small source, never a copy synced back. Point out the pattern when seen. Slots
  kept on an item are an `ItemContents` (a crafting card's, a held golem's parts and hands).
- **Documents, comments and the user's pages say what is, never what changed** (the user's, 2026-12-31): no
  "no longer", "used to", "since version", no mistake's story, no "seen failing". A reader has no before to
  compare; what changed goes in the commit message. An opening says what the page is, in a line or two, and
  a detail goes at the device, method or rule it's about.
- **Named constants**, each with a comment, for every tunable; no magic numbers.
- **Every setting's default lives in one place** (`config/Defaults`, the user's, 2026-11-18): nested
  classes a group, a commented constant a setting, its key in `config/modularcomputers.properties`
  its path there, in snake_case (`Defaults.Power.Cost.Robot.WALK` is `power.cost.robot.walk`), grouped as
  OpenComputers grouped its settings. Code reads a setting's value through `ModConfig` (and the
  holders it configures), never from `Defaults`. A setting with no default of its own (a type's own
  ring depth) has no constant and is documented as falling back. The file is `.properties`, dotted
  keys under section comments (the user's: a line stands alone, no parser to get wrong).
- **No old-save compatibility:** formats change freely, without shims.
- **Debugging:** run one quick test before a long suite after a risky change
  (`--tests '*McosTest.haltPowersOff'`, under `timeout`). A test that fails alone but passes with its
  class is a timing bug (a cold JVM's slow board calls make a different, legal state): make that
  state on purpose. Spawns failing at random are usually memory running out. Before shrinking
  memory peaks, compare what stays resident to the minimum. A hang is a thread dump away.
- **Every fix, feature and design change looks for its similar cases** (the user's rule): the
  same scenario in other devices, blocks, programs or states (disconnected, missing, held by
  another board, over capacity, unloaded, off), and makes the change a rule the code enforces for
  all of them, not a one-off for the case reported. Say which cases were found.
- **A mistake leaves a lesson and a test** (the user's rule): a bug fixed gets a test that fails
  without the fix (run it without the fix once to see it fail), and what made the mistake easy
  goes in this file, as a rule or a pitfall in the present tense, so the next change doesn't make it.
- **Open items live in `.agents/ISSUES.md`, and nowhere else:** a bug, a gap, a decision waiting
  for the user or something to check or measure is added there when found, never noted in another
  doc or a code comment (those say what is); the commit that resolves one removes it.
- **Subagents** doing file work in parallel get disjoint scopes and no bulk edits, and each its own
  test class (they share one Gradle build folder: a run's results may be another's; run your own
  tests again once they're done). A subagent's prompt is written before it's launched.

## Layout

- `common/src/main/java/com/payonel/modularcomputers/`: `board` (`BoardAssembly`, the populated
  board: parts, devices, power, saving, whatever holds it; `BoardHost`), `block` (block entities, cables:
  `Cabling`, `CardWorld`), `bus` (`Bus`, `BusOrder`, `BusHolds`, `BusPower`, `Device`,
  `DeviceQueue`, `InterruptLine`), `device` (cards, disks, terminals, `DeviceQueues`), `machine` (`Machine`, `Motherboard`,
  `MotherboardApi`, CPUs, EEPROM), `runtime` (`LuaRunner`, `Board`, `WaitSource`, `Handle`, device methods),
  `display` (`TextBuffer`, `VtDecoder`), `console` (`ConsoleSplitter`), `network` (packets), `menu`,
  `item`, `power`, `platform` (`Platform`: what a loader must do).
- `common/src/main/resources/data/modularcomputers/lua/`: `cpu/machine.lua` (the firmware),
  `eeprom/` (the boot EEPROM), `mcos/` (the OS: `init.lua` the kernel, `lib/modules/` its modules,
  `lib/` libraries, `bin/` programs, `etc/` settings, `usr/share/man/` man pages).
- `fabric/`, `neoforge/`: each loader's entry point and test mod; `scripts/`: art, sound, host tools.
- `docs/`: the manual, a Jekyll site GitHub Pages builds from `master` (the wiki: hardware, devices,
  mcos, tutorials). `docs/programs/` is generated from the man pages by `scripts/docs_programs.py`
  and never edited by hand. `.agents/`: notes for agents and contributors (the plan, the open
  issues, testing, versioning, how to write the manual), kept out of the published site.

## Decisions, and why

### Two loaders, one mod

Fabric and NeoForge (not MinecraftForge: the mods that kept up moved to NeoForge). Why NeoForge at
all: the mods worth meeting (Ender IO's conduits, More Red's and Project Red's bundled cables) are
NeoForge-only. Code is written once against the plain game; each loader only starts it and adapts
what the game can't do:
- **Registration** is the game's `Registry.register`: Fabric allows it any time; NeoForge's entry
  point runs the common init in its first `RegisterEvent`. No `DeferredRegister` layer.
- **Packets** are the game's (`ClientboundCustomPayloadPacket`); only registering them is the
  loader's, from one list. A packet goes only to a client that takes it. One about a terminal or a
  computer names it by `HostRef` (a block's position or an entity's id), found on each side and
  checked for reach on the server; views find it as a `ViewHost` (a screen view and a parts view)
  or a `BoardHolder` (its board and power light), so a golem's screen works as a block's.
- **World saves** reach the mod through a mixin (`MinecraftServerSaves`) on both: NeoForge has no
  event before a save.
- **Server game tests** are the mod's own `@GameTest`, registered by each loader's test mod, so all
  run on both. **Client tests run on Fabric only**: NeoForge has no client test harness (the one
  port of Fabric's is unlicensed and abandoned). NeoForge is a second build, not a second test target (the user's,
  2026-12-28): it gets the shared server tests and nothing more (no release-jar run, no client);
  the two loaders needn't be tested alike.

### Faces

Every device that takes a face takes it through `Face`, and answers with the same names (the user's rule for
every device, now and to come): `front`, `back`, `left`, `right`, `up`, `down`, strings only (the user's call: no
constants table, as OC's `sides` was). **They're the faces of what holds the device, never a card's** (the
user's, 2027-01-02): a case, a hub, a robotic piston, a robot has faces, left and right its own, as if it faced
out of its front (the user's, 2026-10-29, as OpenComputers' sides: a block and a robot facing the same way
agree); a card has none, nor a position, nor a heading, and uses its holder's. **No device names the
world's directions** (`north`...: they'd mislead, as nothing knows them: the user's): a robot goes by faces and by its
heading, a belief. So a program works however its computer's turned. Every block whose faces are named has a
front with its own look, facing the player who placed it (a case's, a hub's card bays, a robotic piston's status
panel, whichever side its cable port is on), always level, so left and right always mean something. A device's code knows no
direction of the world: its holder turns faces into them (`FieldProjector.Frame.side`), as it's asked, so a robot's
follow its turns.
- **A redstone card sets and reads redstone in the world round its holder**, a robot as a case (the user's,
  2027-01-02: it's the card's doing, not the robot's, so it goes where the robot goes). The game asks a place's block
  for its signal and a robot is an entity, so `GolemRedstone` keeps what a robot's cards put out by the space it's in, and the mixin
  `EntitySignals` adds it to `SignalGetter.getSignal`, which every block that looks for a signal goes through; neighbours are told
  as a block's are, when it changes, moves, turns or goes. Its `down` is the block under it and the one in its own space it stands on (dust, a plate, a rail; the user's): the stronger read, both powered (`GolemRedstone.onto`).

### The look

Blocks, items and their GUIs share one aesthetic, and new ones keep to it: a GUI shows the device's
own insides as real hardware would look (the case view is its motherboard: a green board, gold
traces, sockets and latches, silkscreen labels in the game's font), its controls are that
hardware's parts (switches, LEDs, meters), and every texture comes from the scripts in
`scripts/art/` with their shared palette. Every item has a hint (`Hinted`): a summary in its
tooltip, and with Shift held, details above the crafting grid of how it works and what crafting
it does (a disk used in a recipe loses its files). Every view of a computer, a screen or a card
holder has one button column (`ComputerButtons`, the user's: the same buttons in the same places in
every view, an icon a view that never changes, the open one ringed in yellow): power, the screen
view, the parts view, a robot's hands, the cards' tabs; a view a block lacks is dimmed, not removed.

### Items

Items stack to 64, except what holds data (EEPROMs, disks). A part that's been in a machine carries
its id and stacks only with identical ones; crafting it alone clears it (a new device). **A device's label and the game's name of it are one thing** (the user's, 2027-01-02), with one home, the game's own: an
item's custom name (an anvil's), a placed block's (`BlockName`, as a named chest's), a robot's (the entity's, a name tag's). So
`setLabel` (mcos's `label`) names the item, naming it on an anvil labels the device, and nothing keeps a copy (`ModComponents.labelIn`);
a program's is as long as an anvil's at most. It can change with no program doing it, so mcos asks the board as it's read (`k.label`).
Crafting it alone clears it with its id. It's called a label everywhere, a robot's too, which has a `getLabel` and a `setLabel`
of its own beside `board`'s. Every disk
tier comes with mcos (its files are made when the disk is first installed); crafted alone it's
blank, and its files leave the world save when the player takes it.

### The machine is a real PC, abstracted

- **A board assembly is the computer, whatever holds it** (`BoardAssembly`, a PCBA: the plain-Java
  `Motherboard` with its parts in, their devices, its power buffer and batteries, its saved program):
  a case's block entity holds one, and so will a golem; a `BoardHost` says only where it is, which
  way it faces, and how its holder is saved and shown. Which slots it has is its `BoardLayout`
  (`CaseTier`'s). One board, so a fix to it is a fix for every holder.
- A CPU only runs what the EEPROM holds (a fixed slot, like a reset vector). The motherboard owns
  the bus (cases change; the board's firmware doesn't).
- **No halted state; aborts** (user design, 2026-10-26): the only clean ways out are the board's
  `poweroff` and `reboot` (and the power button); anything else aborts: off, its power light
  blinking amber until the next power-on (`Machine.isAborted`). Aborts are a program leaving its
  EEPROM (returning, or an error), nothing to run at power-on, its power running out, its CPU or RAM
  changing under it, or its program not saved with the world (`Shutdown.Cause`); disks, cards, the
  EEPROM and batteries swap while it runs. Why is the board's record (`Shutdown`, a chipset's
  power-failure flags, saved with it), read at the next boot (`board.lastShutdown()`; mcos's
  `/sys/firmware/last_shutdown` and its log), and by the planned scanner without powering it on.
  mcos's `halt` powers off. **Restore on AC power loss** is the EEPROM's NVRAM (it goes with the
  chip, as a BIOS setting goes with its board's CMOS): a power-lost abort powers itself back on when
  power returns. Tests' programs park (`Program.park`: a wait nothing raises) instead of halting.
- **Boot order is the EEPROM's NVRAM, not the bus's** (user design, 2026-10-25): a case's sockets are
  fixed connectors, as a motherboard's ports, and the EEPROM keeps UEFI's boot variables on its item
  (`ModComponents.NVRAM`, `BootVariables`): entries (a disk by its id, a file, a label, options), BootOrder,
  BootNext. A closed set of typed values, checked by the chip at every write, never a free store
  (UEFI's let bad writes brick laptops); an entry is checked for its form, not for its disk being
  there (UEFI keeps an unplugged stick's). The factory bootloader is a boot manager: BootNext once
  (cleared first), BootOrder, skipping absent disks, then the bus-order scan (UEFI's fallback). The
  parts view marks the disk it boots, read from the EEPROM item in the slot, so the mark is the
  chip's. In mcos: `efibootmgr` writes them (the chip's methods, through `/dev/eeprom`), and
  `/sys/firmware/efi/efivars` reads them, text a file each, plain names (no vendor GUIDs).
  **An entry's options are its file's command line** (UEFI's optional data; the user's, 2027-01-02), given after the
  disk's address; mcos's kernel takes `console=`, `init=`, `rc=` and `log_entries=` (entries, not `log_buf_len`'s bytes).
- **The console's screens are the EEPROM's NVRAM too** (UEFI's `ConOut`; the user's, 2027-01-01): `setConsole(id, ...)` lists
  them by id, none for every screen; only ids, never what's on a screen. Read at power-on; `bind` and `unbind`
  change the group till the power goes. While none listed is on the bus, every screen is used, so there's always one to type
  at; a new screen doesn't join a console with a list. Nothing in the world clears it: only `setConsole()`, or crafting the chip alone.
  In mcos, `/sys/firmware/efi/efivars/ConOut`, and the method's file in `/sys`.
- **Devices have several names**, as on a real system: a slot path (`sata:0`, `exp:1`), an id
  (`id:<uuid>`, however connected), and virtual names (`console`, UEFI's ConSplitter). The bus keys
  a device by its address (a part's slot path, a cabled device's id); its other names are aliases.
  mcos names every device by its id (stable when a part moves; an open file holds an id, so a stale
  name never reaches another device).
- **A program's name for a device is looked up, never compared:** a wait keeps each source as the
  program gave it (`WaitSource`: a slot path, an id, `"bus"`, `"console"`, a handle) and asks the bus
  what that names now and what it has ready; its answer is keyed by the same name. Nothing is raised
  at an address and matched against names. Why: one device has many names, so
  comparing them as strings misses a slotted card that a program waits on by its id.
- **Bus order** is UEFI-like: the case's connectors fixed, external devices in a saved,
  player-ordered list by id (so late-loading chunks keep their place).
  **A device that isn't connected isn't there for a program** (the user's, 2027-01-01): `board.list()` is what's
  on the bus, and the places kept for the others are the player's to see (the parts view), as no program could
  know of what isn't wired to it.
- **Devices connect by cable, port to port, or by Bluetooth:** a block right against a computer
  (neither's front between them) is on its bus without a cable, as a drive in a dock is (the user's
  call). Screens and hubs carry the connection on; other devices end it. A Bluetooth link is a cable
  with no length: any distance in a dimension, no power, network cards' frames crossing it as a cable
  (the user's: its price is its recipe's).
- **A hub's slots are for cards, a disk's place is a disk slot** (the user's): a case's, a robot's or a Disk
  Station's.
- **A device behind another is on the bus only while its host is** (a Disk Station's disks behind
  the station, as a dock's drives): `Cabled.host` names the host, and `BusOrder` keeps the device
  off, shown offline, whenever its host is disconnected, missing or another board's, and off when
  the bus has no room for its host. One rule in the bus order, for every host to come.
- **A part is one thing in one place, by its id** (`PartHolds`; the user's): creative can copy an
  item with all it holds (Ctrl and pick block, the creative inventory), and a copy is the same part:
  placing an item that carries ids moves it into the world (used up in creative too), a copy of one
  in the world can't be placed, and a copied part in another computer waits off its bus until the
  one in the world goes. Never a new id for a copy (the user's: with one, as OpenComputers gives, nobody can tell which
  is which).
- **A device is on one bus at a time** (`BusHolds`): whichever board has it first holds it; holds
  are worked out afresh as boards load, never saved (long cables and unloaded chunks would desync
  them). **A device remembers whose bus it was on last** (`LastBus`, its board's id, saved with the
  device; the user's, 2026-12-31): its own computer, unloaded and back, finds all it held, as if
  suspended; taken by another board's bus (on or off), it's a hard reset (powered off, its queues and
  counter cleared, what it was doing forgotten, a disk's open files closed), and no board is ever kept
  from taking it (a hold for a computer that may never load would leave it stale for good). The first
  computer, back after that, hears it `left` and `joined` (`Bus.startedOver`).
- **The board's real-time clock is the world's:** game time (`Chassis.time`), the one disks stamp
  files with. mcos's dates are the world's calendar (days from 1, the game's hours, the epoch the
  first sunrise at 06:00), not the Gregorian one: the world has no months.
- **Power is lazy:** devices and batteries settle what they owe when someone looks (every 20 ticks,
  or at an event), from game time; nothing ticks per device (big builds).
- **Draws and costs are settings, read live** (`power.draw`, `power.cost`; the user's, 2026-11-18):
  a device reads its draw from `ModConfig.draws()` as it's settled (`BusPower`'s supplier), a CPU
  tier and a disk tier theirs as asked, and a buffer sized from settings (a photomask's) its size
  as it's used, so a reload reaches everything already built; no device keeps a copy.
- **The yardstick is fixed:** a running computer at the default draws (a tier 1 CPU running and a
  terminal, `PowerUnits.COMPUTER`, built from `Defaults` on purpose). Battery days and the case's
  buffer are in it, so a battery holds a fixed amount and a hungrier computer runs it down sooner
  (a real battery's watt-hours); costs are in ticks of its CPU (`PowerUnits.CPU`).
- **Power is named in one place** (`PowerUnits.rate`, `amount`): a unit a tick shows as a watt,
  stored units as watt-hours. Every draw, load and charge shown goes through them, so the unit's
  name is one change.
- **A device takes data only while a program runs on the board holding it** (keys typed at an off
  computer must not appear at boot).
- **Memory** is the RAM installed, above a measured baseline, so a stick means the same to a program
  whatever the firmware costs.
- **Blocks mark their chunk changed with `ChunkMarks.changed`**, never `setChanged()` or
  `level.blockEntityChanged()`, from anything a chunk's load can reach (`setLevel`,
  `loadAdditional`, a device's `onChange`): the game's calls wait for the chunk being loaded, and the
  server thread deadlocks on itself. Minecraft writes only chunks marked changed.

### The Lua CPU: three layers

The host (a VM runner on the computer's own thread), the firmware (sandbox, budgets, freezing,
device data), and user code, as a real CPU runs firmware under an OS.
- **Board calls run on the server thread** (devices live there), each computer limited by server
  *time* a tick (1 ms), not call counts: fair to the server.
- **Lua runs on a pool of the host's cores** (the user's, 2026-11-12: OpenComputers' threads, 4,
  `computer.cpu_cores`; "let the machines spin"): each computer keeps its own thread, but runs its firmware
  only holding a core (`CpuCores`), from a resume to its next request, given up at each (a slice, a
  call, a wait), handed on first come first served. So a busy loop runs flat out, taking turns a
  slice each with the others; tiers don't change Lua's speed; no tier has a clock rate. Waiting for
  a core isn't a safe point (its reply is pushed, its request gone): a save waits for the next.
- **Syscalls freeze, they don't yield:** a budget callback freezes the whole user chain wherever it
  is, so no user coroutine sees a yield and `pcall` can't catch it. **A board call is a real syscall**
  (the user's, 2026-12-29): the program's `board` functions are the host's (`LuaRunner.boardCall`),
  which only leave a request and freeze; the firmware does all its work on its own coroutine. So
  nothing of the firmware's runs where a program's debug hooks and finalizers do, and the sandbox
  has `debug.sethook` and `gethook` as they are, with no wrapper, no marks and nothing special in
  LungoLua. (Marking firmware functions, or telling the sides by budget, would cost every function call
  or an order hosts get wrong.)
  Keep it: no firmware function on a program's coroutine that holds state or uses the reserve, and
  nothing in a served call that could run a program's metamethod (it would run with no budget).
  **A new slice begins only at a safe point** (the host asked for a call, a wait or a slice); any
  other call goes on with what its slice had left. **The one trust barrier** is here, between the
  host with its firmware and everything the EEPROM runs: a kernel is a player's code, as untrusted
  as any program (the user's, 2026-12-29); mcos is one kernel. Traps (`board.trap`) are the
  syscall instruction; a spent slice stops the same way.
- **Everything a device gives a program waits in a named queue of it** (the user's design, 2026-12-30:
  `.agents/QUEUES.md`; `bus/DeviceQueue`), and a queue is `lossless` or lossy, never a mix. What a
  program asked for is lossless: `actions` (an action's results), a network card's `data` (frames), an
  internet request's or connection's (bytes); what the world does, or a log of what was already answered, is lossy:
  `events`, and a terminal's `data` (bytes typed: a person sees what's lost). A lossless queue throws
  nothing away: full, whoever would add to it is refused, `limit {of = <the queue>, max}` (the next
  action, a frame's sender), or paused (a download). A lossy one keeps all that comes in a tick,
  in the device (the user's, 2027-01-01), then, its program's turn over (`Machine.tick`, `DeviceQueue.trim`), its oldest go, and the next item says
  how many (`lost`, evdev's `SYN_DROPPED`; left out when none). Three calls, the same for every
  device: `board.read(id, queue[, n])` (never waits), `board.queues(id)` (`lossless`, `capacity`,
  `used`, `prefetched`, `doc`) and `board.waitForInterrupt(seconds, id | {id, queue...}, ...)`,
  answering `woke[id]`, the queues with something in them (`.missing`: it isn't there). No device
  method reads a queue (one door), and the world's news never shares a queue with a program's
  results, as a flood of it would bury them.
- **`seq` is one counter a device,** on every item of every queue of it; an action's call answers its
  number, and its result says it (`action`), so a program knows its own result, and the order things
  happened across queues. Zero at a boot; a load goes on.
- **`"bus"` is an id too:** its `events` say what `joined` and `left` (an id, a type), over a load too.
- **`"power"` is an id too** (the user's, 2027-01-02): **a battery is no device; its news and its sensitivity are
  the computer's it runs** (`machine/BoardPower`). Its `events` say each mark a battery's charge reaches, falling or rising: marks
  count from 0%, the sensitivity apart (`board.setPowerSensitivity`, 1 by default, any number over 0), 0 always one; a
  mark said once till another's reached, the last of several passed between two looks. Whatever takes from or adds to a bay's battery tells
  its board (`BoardAssembly.batteriesChanged`). The sensitivity is saved with the board, and kept
  on its item when it's picked up (the user's: `ModComponents.POWER_SENSITIVITY`), a case's and a robot's; so is its bus order (`ModComponents.BUS_ORDER`). A robot's pathfinding isn't (the user's, 2027-01-02).
- **A handle is an id too:** a request's (`runtime/Handle`) is read, waited for and asked its queues as
  a device is. A disk's open file has methods, no queues.
- **Interrupts are level-triggered:** a queue is ready while it has something unread, whoever has
  looked. Every interrupt is a queue's (the user's, 2026-12-31): a device whose news is a state, not a
  happening, has a lossy `events` one deep, its last the only one that matters (`DeviceQueues.withLatest`: the sound card's). Device data is pushed into rings by credit (DMA-like), a ring a queue, so
  input needs no call; news "goes cold" at once, so a key's latency is one round trip. Only the
  firmware caches device data; tier 1 RAM has no cache (every read is a call, slow on purpose).
  **The inbox is what makes reads free** (`LuaRunner.take`, `machine.lua`'s cache): a wait answered
  at the server brings what's in the queues it names that the program reads, as much as each queue's
  room in the inbox (from the RAM), so the reads after it are served from it, no call and no freeze
  (`LuaRunner.readInbox`); and a read past the
  last item, its queue's interrupt not raised, is answered nil by the firmware too, as nothing new
  can have come (level-triggered: news raises the line). A read goes to the server only when the
  inbox is empty and the line is raised. The fill is bounded by the tick's server time
  (`SERVER_NANOS_PER_TICK`): a tick out of time takes nothing, the device keeps its data (the
  handshake), and the program's next read pays a call. That's fairness, not a fault, so no count of
  calls is exact on a loaded host (no test asserts one). Keep these: no read past the end that costs a call, no fill past the budget.
- **Flow control is a handshake, never a silent drop:** a device keeps its data until there's room, and
  a queue's `lossless` says what a full one does. **A result is never lost** (the user's,
  2026-11-11: NVMe's completion queue, io_uring's NODROP): one action runs at a time, so room as it
  starts is room as it ends, and with `actions` full the next is refused at the board. A queue is as
  deep as its device's ring (`RingDepths`, the user's, 2026-11-11: `device.ring_depth.all`, 512, a
  type's own only if an admin sets `device.ring_depth.<type>`, opt-in: a device without a type reads
  everyone's); programs read `capacity`, never assume it. A terminal's and a request's are bytes, their own.
- **A device reports every change to its state, from wherever it came:** an event in its own terms
  (a redstone face's level and whether the change came in, was its own, or another card's; a
  motion; a sound heard; a disk's change by path, or byte ranges raw), in its `events`. The kernel's
  drivers turn events into what programs see (poll, `/dev` lines, inotify), so
  no kernel has to watch for changes.
- **Device methods never block** (a real device's registers don't): a method answers at once with
  what the device has, and a slow action answers its number once it's
  started, its result in `actions` later; a buffered device given a command while one runs refuses
  it (`busy`) rather than wait (see buffered devices, under mcos). `board.waitForInterrupt` is the
  only wait; mcos's blocking reads and commands are the kernel waiting for a process.
- **The field dictionary is `.agents/FIELDS.md`** (the user's, 2026-11-10): every word devices
  answer with, its one meaning, and the rules (camelCase fields, every field always there, `event`
  the method that caused it); a new word goes there in the commit that first uses it.
- **Every failure is one shape a why** (the user's, 2026-11-04): a call refused answers `false,
  {why, ...}`, a table built only by that why's own builder (`runtime/Failure`: `busy`/`held`
  `{id}`, `drifted {drift}`, `fault {condition, part, message}`, `bad_argument {argument, value,
  expected}`, `bad_state {of, value, expected}` (the user's, 2026-11-05: the call fine, what it
  acts on not in the state it needs), `denied {reason, value}`, `limit {of, max}`, `network {reason, message}`,
  `not_found {kind, value}`), each taking every field (none missing: `""` when there's nothing to
  say), its fields' names the field dictionary's (a `name` a registry id everywhere, an `id` a
  UUID, `at` an offset). A `message` is a person's words, never a string to parse (the user's): a
  program decides by the other fields. **A fault is the machine's own** (the user's, 2026-11-04):
  a part it needs `missing` (its message a fixed one a part, `Failure.missing`), an `io_error`, an
  `internal_error` (anything the host threw); **no host error reaches a program** (its text could
  tell of the server: paths, classes), only `i/o error` or `internal error`, the exception logged. A disk's path
  that meets a link stops there, `symbolic_link {at, target}` (SMB2's STOPPED_ON_SYMLINK: the disk
  never follows one), and the VFS goes on. No refusal is a bare string (`Result.fail` takes only a
  `Failure`). mcos's
  kernel reads a failure through `k.invoke` (its why as a word, then the table), and an ioctl
  gives a program `nil, why, errno, failure`, a `fault` as `EIO` (a driver's own failure on Linux; a line
  written too: the user's, 2026-12-31), any other refusal `EINVAL`; an end says it flat (its why's fields beside `why`).
  **A `network` failure's message is its reason's own** (`Failure.network`'s table: a closed list of
  reasons, each its words), never Java's text, which goes to the log; what isn't the network's (the
  card's bug) is an internal error.
- **Device failures are soft:** no device can stop the machine; only the program's own error or the
  board's supervision (CPU gone, power gone) ends a run. External devices are hot-plugged: one
  that isn't there isn't on the bus, and calls to it fail at once.
- **Saving a running computer** (Styx) happens at a safe point with no call in flight, so a save
  never splits a program from its devices; no timeouts, no kills (a persist that never ends is a bug).

### Sensors and the Bluetooth card

- **The audio sensor hears what a player at its block would** (the game's range for each sound):
  the sound the game plays, by its id (`minecraft:entity.pig.ambient`), and where; nothing else
  (no category). Just what the game plays, never a stand-in (the user's call,
  over subtitles: a skeleton's step is `entity.skeleton.step`, and the stone under it is silent). It hears every sound the server sends players
  (`ServerLevelSounds`, a mixin on `playSeededSound`) and the sounds players make of level events
  (`LevelSounds`, the client's table, kept by hand; a block broken plays its own break sound).
- **The motion sensor sees only what's in sight** (the user's, 2027-01-01): nothing through a wall (`ClipContext`'s visual shapes, so
  glass is clear, from its computer's middle, its own block left out), and nothing invisible. What comes into view is news.
- **Sensors say where in their computer's frame** (the user's, 2026-10-27): `at = {forward, right,
  up}` from its middle, as the field card's positions (`FieldProjector.Frame`: a block's front and right
  as `Face` names them, a robot's heading and its own right), never the world's axes, so a program
  works however its computer is turned, a robot's as it turns. `CardWorld.tick` takes each holder's
  frame. **Every event says its kind in `event`** (the user's, 2026-11-05): a method's name for an
  action's result, `notice` for a robot's news, and a sensor's or card's own news its own word
  (`motion`, `sound`, `change`); a thing's `name` is its registry id (a creature's type, a sound's id).
- **A Bluetooth card in a computer is a device:** its link (the board it links to) and its board
  are read and set by programs as by hand, on the card itself (its item).

### The Sound Card

Phase 1 is a real card's DAC (user design; phase 2, MIDI notes, is in the plan): programs write
samples, and it plays them at its format's rate (8000 to 44100 a second; unsigned 8-bit, signed
16-bit, or IMA ADPCM, which it decodes itself, as a Sound Blaster did: no codec dependency). Its
buffer holds a second; a write takes what fits (the handshake), and its `events` say how full the buffer
is as it goes from above half to half or below, and as it runs out (the user's, 2026-12-31; a Sound Blaster's half
and end interrupts): whoever was refused a write, or waits for the end (`sync`), tries again at each. What's
queued is saved with it, as its program is. It plays by game time: each tick its block
sends what's due, still encoded, to the players near it (`SoundCardPayload`), and their games play
it through a sound whose samples come from a stream (`SoundCardSpeakers`: NeoForge's and Fabric
API's stream hooks, one class answering both). Stereo is two mono speakers half a block either side
of the block, its left channel on the left of a listener facing its front (a pair of speakers'
way: the block's own right): OpenAL doesn't place a stereo sound in
the world. Its volume (`setVolume`, a percentage; the user's, 2027-01-01) is the card's, as a mixer's, so an open leaves it; it's the
game's sound volume, no more: a quieter card fades with distance as any sound does. In mcos it's OSS's `/dev/dsp` (`dsp1` the next): an open starts at OSS's defaults (8000,
u8, mono), so `cat file.raw > /dev/dsp` plays, and OSS's ioctls set the format; `aplay` plays WAV
files.

### The bot golem

A robot a block high, an iron golem's look (user design, 2026-10-24), in two tiers (the user's,
2026-10-26: a tier 1 walks; a tier 2 flies too, has a second battery bay and 4 RAM, the same cards
and storage, and looks more advanced: dark steel, its nozzles' collars round its leg sockets; an
entity type a tier, so the board's layout is fixed as it's made): an entity holding a
`BoardAssembly` (as a case does) in `GolemLayout`'s slots: its batteries, its RAM, a disk, a gold slot
taking only a tier 1 screen (its face, drawn by `TerminalFace` as a case's front), 2 cards, and its
robotics device soldered onto the last lane (`/dev/robotics0`), the only way it moves and acts: it
never acts on its own (no goals). The device walks it to a point relative to itself, at a player's
walking pace, turns it, and stops it; each ends in a result. **Its moves are deterministic** (the
user's design, 2026-10-25): it always knows its exact
**position** (the user's word: robotics' "pose"), odometry from an origin a dimension (set at its
first tick there or by `setPosition`, on a
block's middle at a right angle; kept through reboots, shoves, fields; lost only when it's an item),
and `walkTo`/`flyTo` go to places by it. **Places are `x, y, z, heading`, the game's own** (the user's, 2027-01-02: x
east, y up, z south; heading 0 south, 90 west, 180 north, -90 east, F3's), **and a belief:** set down it's at 0, 0, 0, heading
0, whichever way it faces, and `setPosition` (trailing numbers left out are 0) is the one place its position
and heading are corrected: with the GPS card's `get()` they're the world's. Distances from the robot itself (`walk`, `fly`, an
`at`) stay forward, right, up. **Every move ends squared** (the user's, 2026-10-29):
on a block's middle, whole blocks from its origin (a flight's feet height too; a walk's `up` is a
whole change of elevation), within `RoboticsDevice.SQUARED` (a 4096th, the game's own grain for an
entity's moves), else refused, `bad_argument` with `expected = "squared"` (the argument that
wouldn't end squared); `walkTo`,
`flyTo` and `setPosition` take whole numbers, `walk` and `fly` any (the rest of a stopped move).
A move faces as it began (it squares its heading up, and gives it back), or ends not `ok` on the
last middle reached; turns are right angles. **Each command goes from where the last left it**
(the user's design, 2026-10-27; "plan" in the code): its robotics is buffered (one command at a
time); a shove away from there (in the air, or a piston's standing on its legs: the user's, as
flight's) is drift, said as a notice, `why = "shove"` and its `drift`, once the shove's over (once a shove), and it stays
where it was put: **no way back of its own** (the user's, 2026-11-03: the program corrects it,
`walk()` or `fly()`, or takes where it is, `stop()`); a fall moves that point nowhere either, only a
stop does (`stop()` always takes where it is, a command running or not). A move goes straight to
its target, measured from where its last command left it (a landing too), so a series of commands
ends the same however it was shoved. **Positional commands are positional, always** (the user's,
2026-11-03): they act where its last command left it, never take it back there; off that spot
(out of its block, its middle's: half a block either way; or facing another right angle:
`Body.offSpot`), one answering at once (`POSITIONAL`: scans, its hand's, a crafting card's) fails
`drifted`, and one over time without moving it (`POSITIONAL_OVER_TIME`: turn, turnTo, swing) ends at once,
`drifted` with its `drift` (`DeviceQueues.drifted`). **What no program asked for is one event, in its `events`** (the user's, 2026-10-29),
`{event = "notice", ...}`: a shove (`why = "shove"`, `drift`), a fall (`why = "fall"`, `drift`,
`below`: the user's, 2026-11-04, one notice as it begins and as it lands, in pairs, a caught fall's
end its flight's), and a field's hold (`why = "held"`, `id` the field's own as it
takes hold, `""` once it's let go and down: the user's, 2026-11-04),
and a pathfinding walk's way blocked by what it didn't expect (`why = "blocked"`, `name`, `face`,
`position` where it stood: the user's, 2026-11-14, `DeviceQueues.blockedOnItsWay`); its `actions` hold
results only, each named after its method. `position` is where the last left it
(a command, so it waits its turn); `get` is live (where it really is, its drift). `stop` is free and
at once, where it is (no centering), answering where; the next command goes on from exactly there,
on its legs as in the air, its heading the nearest right angle (the user's: a stop squares nothing,
and the move after it must still end squared), the origin stays. The docs say "where its last
command left it", never "plan" (the user's: the word hides what it means). **Every walk goes direct**
(the user's, 2026-11-14): a straight line across from where its last command left it to its target
(`walk(3, 4)` on the diagonal), never turning (it strafes and backs up), stepped by `GolemStride`:
its body, as wide as it is, goes into every block it crosses (a supercover, `GolemGround.sweep`: no
slipping between two blocks meeting at a corner), each judged as it goes in (`GolemGround`: a floor,
nothing to stand on, a wall, or barred), its feet on the highest floor under its body, each change
of it a step `GolemSteps` judges: without pathfinding (the default) free within its elevation (the
block its feet are in: slabs), a block up at a time only toward `up`, down three at most only
toward it, the first thing on its line that stops it ending the walk; off its line as it begins (a
shove), it goes back to where its last command left it first. **Walking, it shoves what's in its way**
(the user's, 2026-11-15): what the game lets be pushed (`isPushable`, and not a vehicle with riders,
a rider, or held in a field) it pushes out of the space its body goes into (`GolemShove`: aside, to
the side it's on, else ahead; by the game's collisions, `move(SHULKER)` as a shulker's shell pushes,
never into a block; a player by its motion, as knockback, its game moving it), and walks on, the
shove no drift of its own; what can't be pushed (a standing golem, a walking one too, an armor
stand, legs), or pushed with no room to go, stops it as a block does, `name` its type's id; what's
no body (an item, an arrow) it passes. Only a walk shoves (the user's, 2026-11-18: it needs legs):
on its thrusters any body in its way stops it (`GolemShove.met`); a field's carry passes through things. **Water passes, every other fluid
blocks** (the user's, 2026-11-14), as fire does, every move alike (`GolemGround.bars`: a walk, a
flight, a landing, and every way pathfinding finds): it and its legs never float or swim, no current
pushes them, it sinks through water and walks the bottom, its hand works under water as on land,
and nothing burns it (`fireImmune`: a fall into lava neither). **With pathfinding**
(`setPathfinding`, kept like the origin) a walk is Bug2's (the user's, 2026-11-14): it walks the
same line (drawn once a walk, from where its command started: a detour or a shove doesn't draw it
again, a field's carry moves it, but not a way its search found, which is the world's: let go on
one, it searches again from where it's set down, no notice), its elevation free on the way (`GolemSteps.freeStep`), and where
something stops it, `GolemWayfinder` searches once, all in that tick, from the last block's middle
it reached, for the nearest way back onto its line past what stopped it and where it left it (a
block whose middle is within a block of the line, or its target), within `robot.pathfinding_range`
blocks walked (96 by default: the game's own range) and the game's own budget for a search that
far (`NODES_PER_BLOCK`, 16 places a block: a way too winding is no way, no mazes, the user's); none,
it's blocked (`name = ""`, its face toward its target), on the last middle it reached. The search
is an A* whose every step is judged by the walk's own code (`GolemStride`), so a way it finds is
one its walk takes and nothing its walk refuses is a way; it follows the way as found, and only
what that way didn't expect (its stride stopped on it: a block placed, a door shut, a thing it
can't push: its search sees no things, the user's, so one that stays is met again, every time) makes it say so
(the `blocked` notice) and search again from there, the same rule, as often as that happens (the
user's: no count, no cleverness; a program decides). Nothing on its line it hadn't met is news.
A walk itself goes however far it's told. A flight's way is the game's for fliers, found whole
within the same range (its follow range, set from the setting at each flight), made to agree with
a flight's moves (`GolemWayfinder.flights`: what bars it is blocked to its search). Both see only
the loaded world: an unloaded chunk is nothing (no floor), never loaded by a look, and kept out of
the server's shared cache of places. Its search isn't saved: a load gives the walk again (as every
command), its line from where the command started, on from where it is. It names faces in its own frame only (`front`, `back`, `left`,
`right`, `up`, `down`; its left its own, as it turns and walks, as `Face`'s is a block's); `turn` is `left`, `right` or
`around`, and `turnTo(heading)` faces a heading, the one it believes, as `walkTo` goes to a place (the user's, 2027-01-02); a block's direction it reads is turned into that frame. It
scans all six spaces at once (a list of every thing in a space, its creatures and items then its block, air too, each `{kind, name, id, at}`: the user's, 2026-11-04, the field card's `scan` the same shape), and works with its hand (its main hand, one item: a slot in its view,
kept on its item when picked up) as a player does, through the loader's fake player standing where
it is (`Platform.fakePlayer`, `GolemHands`): the game's own interactions (placing, doors, buttons,
buckets), breaking in a player's time with its tool (on its thrusters as a player off the ground: the
user's, 2026-10-29, flight does everything; in a field it's frozen), a hit with its weapon's damage (its modifiers put on the fake player, which never ticks, and
its swing's strength from the time since its last), a container's items in and out as a hopper
moves them. What a broken block drops (or its hand is given) is caught: its storage first, else its
off hand (a background catch, the user's: atypical, so storage is always preferred), else it stays
in the world. Every swing ends in its result, whatever it met (the user's, 2026-11-10: a creature
hit or air there ends at once): the thing it met, `{kind, name, id}`, and how many of
what it broke it `kept` and `dropped`.
- **It flies two ways, each with its price** (the user's design, 2026-10-25), never with its legs
  on and its tools as on the ground: on its **thrusters**, built into a tier 2 (a tier 1's thruster calls fail: a `fault`, `thrusters` missing), no card (`fly`, `land`;
  `fly()` takes off where it stands), its legs left standing where it took off (`GolemLegs`, a boat's kind of object), red
  beams from their sockets, 25 blocks a second, five CPUs' power a tick by default (`power.cost.robot.thrusters`); legless it walks nowhere,
  works as a player off the ground does (its hand's fake player off the ground: the game's rules,
  a break slower), ignores
  block triggers, and can be shoved; `land` comes down onto its legs below it and refuses with none
  there, but `land(true)` (the user's, 2026-10-29: a crash's landing, safely) comes straight down
  without them, still running; a landing comes down at its flight's speed till it's
  `LANDING_SLOWING` above where it lands, then slowly (the user's, 2026-11-18: as a drone's
  autopilot lands), paying thrust all the way; **on its thrusters it shoves nothing** (the user's,
  2026-11-18: a flying bot needs legs to shove; only a walk does, `GolemShove`): a flight's or a
  landing's way meeting any thing, a pig too, ends it `blocked` by the thing's type, hovering; a fall on its legs is a `fall` notice as it begins, and a tier
  2's flights are taken mid-fall (it catches itself, its legs dropped); `stop()` then `fly()`
  catches it where it is (the user's, 2026-11-03: a `stop()` lets a fall
  go on, as it isn't something the robot does, but takes where it is). Or carried in **a field**, its own too, legs and all (10 blocks a second): stasis, as for
  any creature (the user's, 2026-10-27): its robotics freezes (a command over time given then is taken and waits in stasis till it's let go, the user's, 2026-11-04; one at once is refused `held`, mcos waiting; held from the moment a field takes hold, `Body.held`;
  a swing under way pauses, its break going on once let go, the user's, as a move's does; no tools, no looking: `scan` is positional, so it keeps its turn as every
  ordered command does, no exception for a field, the user's, 2026-12-29), and only its robotics (the user's, 2026-10-29: its
  body is held, and robotics is its one device acting in the world), so its other devices go on (a
  crafting card's craft under way goes on); what a held robot would do waits, judged by the actor
  (the user's): every crafting card command, its start of a craft and its moves between its own
  slots too, as the robot is what works the card (in a case there's none); a `held`
  notice as it's taken and as it's let go, and the carry moves its
  origin with it (its odometry never saw it: a kidnapped robot, told where it is by `setPosition`);
  nothing shoves it; it isn't flying. Legless with nothing holding it up (its program ended, its power gone, a field let go), it
  falls and powers off, a torso on the ground. Picked up legless it's a torso item; torso over legs
  is a golem again (`GolemAssemblyRecipe`, the torso's components kept). Either item, used crouching
  in a hand, opens its parts view on the item (the user's): parts, hands and cards' slots read and
  written there (`ItemContents`), its board off (an item runs nothing).
- **Mobs fear it** (the user's): spiders (a skeleton riding one with them) avoid any golem, chickens
  and cows a flying one (on its thrusters; held in its field isn't flying), sheep none: an `AvoidEntityGoal` added as each
  registers its goals (`GolemFear`; mixins `SpiderFear`, `ChickenFear`, `CowFear`).
- **One answer says it all** (the user's): a program never checks twice. `store` answers `true, 0`
  when nothing it was asked to move is left, else `false` and how many are (never `false, 0`);
  no container is a failure (nil and why). `drop` fills a container there first and answers how
  many went into the world. A face left out is the front for containers, below for drops. A player's hit picks it up as its item, parts kept; nothing else harms
it; it's solid, as a boat is (players walk into it, not through it), and standing nothing shoves
it (players, mobs, knockback, another golem's walk; `standing`: on the ground or walking, thrusters off; hovering it's pushed, even
resting on its own legs) but a piston, which moves it as it moves anything. Off its legs it pushes
nothing, not even the game's crowding (the user's, 2026-11-18: a flying bot can't shove, period):
`push(Entity)` moves only itself and `doPush` does nothing, so a creature against it moves it, never
the other way. Creative
only until the Advanced Robotics Assembly. Its board's state reaches players by
`BoardStatePayload` (an entity has no block update), its screen's rows as a block's do.

### The piston card

A robotic piston's API in a robot (the user's, 2027-01-02: it gives the robot strength, to handle blocks as the
piston does), and it needs robotics as the crafting card does: in a case or a hub its moves fail. Plain and sticky, as
the block is. One API in code too: `Pushing` is the methods, `PistonMoves` the moves, `PistonArms` the arms in the
world, for the block and the card alike. An arm is the block's own arm block, out of the space the robot stands in,
only while it stays there: it comes in, pulling nothing, as the robot moves, turns, is moved or goes, or its card does
(`BotGolem.tickArms`). An arm of its own doesn't push the robot (`getPistonPushReaction`), and broken, it's only the
arm. Its moves come after the robot's and are positional (`drifted`), and the robot is free while an arm moves. A push that
can't go is `blocked` and nothing more: no drift, and no recoil in the air (the user's: a flying robot holds its place). **A move costs by the block** (the user's, 2027-01-02; the block's as the
card's): those it moves, or in full those it pushed on when it fails; what a sticky one's arm brings back after a push too (`PistonArms.tick`); an arm alone costs one; on the robot's thrusters twice as much
(`power.cost.robotic_piston.flying`).

### The GPS card

Where its computer is in the world and the way it faces, `get()` → `{x, y, z, heading}`, whole blocks and
degrees as F3 says them (the user's, 2027-01-02); a robot's own as it is then. Its `events` say the same as either changes, lossy and one deep (the user's, 2027-01-02). No range, no
satellites, works everywhere.
Data only, never coupled to robotics: a program gives its numbers to `setPosition`. Its recipe is a compass and any
map (the user's: it needn't be empty).

### The crafting card

Storage and a 3x3 grid on a card (user design, 2026-10-24): its slots live on its item (the
vanilla contents component, read and written by `CraftingStorage`, its one home), so they go where
the card goes. Any computer takes it, and its view gets a tab a card (right of the buttons) where a
player crafts by hand, as at a crafting table (the game's result slot). Its methods need robotics:
in a case they fail (a `fault`, `robotics` missing), in a robot `CraftingBench` works them (the game's recipes;
what's made into storage, all or nothing: no room, no craft). Its commands (all but `list`,
`get` and `stop`) come after its robot's: robotics is how a robot handles things, its hands at a
grid too (the user's, 2026-10-27 and -28), so each waits for the robot's moves to end. A craft's
start costs the robot nothing: the craft is then the card's own work, a tick a craft, the card busy
(its next command waits) and the robot free, so cards craft side by side; its `stop` is its own,
and the robot's leaves it (one device's stop isn't another's). Its `/sys` file `items` says what its slots hold,
a line each, and `echo > methods/drop` there dumps its storage below.
A view's tabs are one mechanism (`SideTabs`, the user's): a tab for each card whose kind
registered one, each opening its panel left of the board (the bus order is the parts view's own
panel), the same list in the screen view; a new card's tab is a registration, nothing else.

### The energy field card

It suspends one creature or item in a field (user design, 2026-10-24): an `EnergyField` entity, saved
with its chunk, its hold the world's record (`FieldHolds`: the user's, 2026-11-04, under buffered
devices), holding what it holds in place each tick and moving it with the
game's collisions (never through blocks, never moving blocks), drawn as a sphere round it. What a
field holds can't act, enforced by mixins asking `EnergyField.held`: a mob's AI doesn't run, a
creeper's fuse dies and it can't blow, a player can't attack, use or break (their client's position
is overridden by teleports). Positions are in its computer's frame (`FieldProjector.Frame`: a
block's front and right as `Face` names them; a robot's heading and its own right), and it reaches
16 blocks from its computer, except a robot holding itself, which carries the card. It lets go
without power or a running program (it's ticked powered or not, so it knows), never because the
process that captured ends. A robot it holds is in stasis too (its robotics frozen, its origin
carried: the bot golem's). Its `capture`, `move`, `moveTo` and `release` are commands (buffered: a release
waits for a move under way). `move` is by so much and `moveTo` to a place, both exact (the user's, 2027-01-01: no
block middles, as a field tracks no position of its own and what it catches is rarely on one); `stop` is free, ending a move where it is and holding on (the user's,
2026-11-03: one door, a stop is a stop; to let go at once, stop, then release).

### The charging pad

A plate a robot stands on to charge (user design, 2026-10-24): green particles round it while it
does. Its power is a device's, as the Disk Station's: the bus's while a running computer has it,
else its own buffer, which its battery fills. It charges the robot's batteries in series, the first
bay's first (the user's; a board drains them from its last), its board's buffer without one, ten
running CPUs' worth a tick by default (`power.rate.charging_pad`). Its device (`charger0`) says what it's doing and
what's docked on it (`docked`, a board id, whatever it is: the user's), and reports each coming and
leaving (`docked`, `undocked`, its `id`).

### The operator card

Creative only (OC's debug card, named for Minecraft's operators: Lua has its own debug). It runs
server commands as a command block does, at its block, with a command block's permission
(gamemaster: `time`, `weather`, `give`..., not `op` or `stop`); each command is logged on the
server. A command that ran answers `true` and what the game gave of it, nothing added (the user's,
2026-11-10: the card dispatched it, the rest is the command's, as an HTTP response is a server's):
`{successes, result, message, key}`, a command block's success count, its last run's value, what it
said, its last message's translation key. It has no `get` (the user's, 2026-12-30:
it has no state of its own, as the internet card, and `command` answers for itself). Its
`events` are its log, a `command` event a command run.

### The internet card

HTTP and HTTPS requests, raw TCP connections both ways, and UDP (OC's internet card; the user's recipe: a cobweb and an eye of
ender). The card speaks HTTP itself (`HttpExchange`, its own small client), since TLS is beyond a
program's Lua. A program uses the card as any device (the user's call: no `sys.http`): its methods
start a request or a connection, whose answer is a **handle**, an id like any (the user's, 2026-12-30), and
the action's number. **Both work as any device's actions do** (the user's, 2026-12-31: conformity;
`InternetHandle`): each has two lossless queues, `actions` (its start's result and its `close`'s, each by its
number; a request's result is its response: status, message, headers) and `data` (bytes as they come, `""` at
the end, a read failing with why it broke; the card joins what came, never the kernel, the user's, 2026-11-13; its buffer is
`internet.response_buffer_kib`, 64 KiB, so a request carries its buffer a tick at most, and a full one
pauses the download). A download isn't
kept over a world save (the user's): after a load its handle is dead, `network connection_lost`, and
so says its entry in the log, the card's `events` (each
entry a request's end, the user's, 2026-11-05: `{event =
"request", action, ok, method, url, ...}`, its `url` and `method` always, its `call` only a failure's and
debug detail, a body cut to 16 bytes; a request closed first `stopped`; a connection as it's made or not, a port as
it's opened or not). `lib/http.lua` is the
library on its ioctls; `wget` and `curl` are built on it. **It's a program
running on the server's network, so it's kept to the public internet** (`InternetPolicy`):
loopback, private, link-local (cloud metadata), CGNAT, multicast and reserved ranges are refused, in
IPv4 and IPv6 (embedded IPv4 judged as itself); every address a host resolves to is judged, and the
socket opens to the address judged (no second lookup: no DNS rebinding); redirects are the
program's, so each hop is judged again; a request can't set the headers that frame it (Host,
Content-Length, Connection...), carry line breaks, or send credentials in its URL; no proxies,
cookies or server details are sent. Admins can turn it off, allow or deny hosts and ranges, and set its limits
(its timeouts, the sizes of a response's headers and a request's body, requests a card and a
server): `internet.*` settings, each request taking them as it starts (`InternetLimits`). 0 is no limit for
a timeout or a count (the user's, 2026-12-31, as curl's `--max-time 0`), never for a size (the server's
memory); a card's default is 2 requests, and a computer that wants more takes more cards.
- **A raw connection** (`connect(host, port[, tls])`, the user's, 2026-12-31) is a handle too
  (`InternetConnection`, over `TcpConnection`), and **nothing of a device waits** (the user's: blocking is
  an OS's): `connect` and `close` answer at once, and their ends are in its `actions`, a non-blocking
  socket's way; `write` takes what fits, its `events` saying when there's room, as the sound card's. `close` sends
  what's unsent first, given up after `internet.write_timeout` with none of it taken. As it
  breaks its `events` say it's empty, so who waits for room hears. `shutdown` says nothing more will be sent, its result
  saying when what was written has gone. In mcos a handle's bytes are its descriptor's (`sys.read`, `sys.write`), all
  else its ioctls (`lib/modules/handle.lua`, which the sockets are built on too).
- **Listening and datagrams** (the user's, 2027-01-01), each off by default (`internet.listen`, `internet.udp`) and only on
  the server's ports listed (`internet.listen_ports`): `listen(port)` answers a handle whose `events` say how many connections
  wait and whose `accept()` takes the next, `nil` with none (a connection's handle, connected); `openUdp([port])` one whose
  `send(host, port, data)` is an action, and whose `data` is lossy, a datagram an item, as UDP is. Who reaches those ports is the server's
  network's to say, so `internet.lan` and `internet.deny` don't judge who connects or writes in; where a datagram goes is judged, but for
  an address and port that wrote to it first. No TLS on what's taken. A connection taken has no entry in the log.
- **mcos's blocking form is a socket** (the user's): `sys.socket("stream", "inet")` (`lib/modules/inet.lua`),
  whose `connect(fd, host, port[, {tls = true}])`, `accept`, `read` and `write` wait, and whose `close` doesn't, as
  Linux's; `"dgram"` is UDP. None waits with `O_NONBLOCK` (`connect`: `EINPROGRESS`, `EALREADY`, then how it went). It fails with Linux's errnos, the card's own failure after them. TLS is the card's, so it's an
  option of `connect`, not a library over the socket.
- **Connecting counts as a request, connected doesn't** (the user's): a connection's cost is its buffers,
  both ways, in its computer's RAM. An autosave leaves it open; its computer unloading, stopping or
  losing power resets it, what's unsent lost; after a load it's dead, `network connection_lost`.
- **Requests and connections share what they have in common:** `Dialer` connects for both, under one
  policy, one `internet.connect_timeout` and the same counts. `internet.tcp` turns connections off;
  `internet.lan` (off) opens the private ranges, never the server itself; `internet.ipv6` (off) uses
  IPv6; `internet.deny_ports` (25, mail's) refuses ports on any host.

### Network cards

OC's broadcast and peer-to-peer messages in a real NIC's shape. A wired card sends frames over the
cables, a WLAN card through the air, to a card's address (its id, a MAC) or to every card it
reaches; nothing routes between the two networks. WLAN cards come in OC's tiers and ranges (tier 1
16 blocks, tier 2 400, their recipes after OC's: redstone torches, an ender pearl); a frame reaches
as far as its sender's strength (OC's `setStrength`, a method), and a send costs more
the farther it reaches (OC's wirelessCostPerRange), taken or refused (the user's, 2026-12-31: the refusal is the other machine's,
and the signal went out; a frame too long never does); any tier hears any other.
- **Over the bus's own cables:** a cable is a shared fabric, not one host's private bus. Two cases
  on one cable are two hosts on it (two Macs on one Thunderbolt cable, SAN hosts on a Fibre Channel
  fabric); the bus devices on it still belong to one board at a time, and frames go between the
  cards. A case ends the walk (a host isn't a switch); hubs and screens carry it on.
- **Ports aren't the card's** (OC's modem opened them): they're the kernel's, in the frame's data,
  so any kernel can put its own protocol on a card.
- **A card never drops a frame:** a unicast frame is taken by the other card or refused at once
  with why (`limit {of = "data"}`: its `data` queue is full or no program takes data there; `network`
  `unreachable`; a frame longer than a card takes is `of = "frame"`, never worth another try); the card never
  retries (software's job, as lossless Ethernet's PAUSE leaves it). A broadcast is best effort (how
  many took it). "Taken" is the card's, never the program's (end to end: only programs can say).
- **Wake-on-LAN** is a device's wake line (PCI's PME#, `Device.wakeLine`), wired whether the
  computer is on or off: a card with a wake message listens while its computer is off, and a frame
  holding it presses the power button. OC's wake message, not a real magic packet; matched anywhere
  in the data, as a pattern-matching NIC does.

### Terminals and the console

- **Terminals are VT102/xterm devices** (a screen and keyboard as one): programs only write escape
  sequences. Their modes (cursor, alternate screen, keyboard reporting) are the terminal's; the
  tty's raw mode is termios, a separate thing. Scrollback lives in the terminal, as xterm keeps it.
- **Sizes:** each tier's largest is OC's screen size (50×16, 80×25, 160×50), and it powers on at it
  (the user's pick, knowing 160×50 is small; no multiblock screens). A program resizes with
  xterm's sequence (`ESC[8;rows;cols t`; `18t`/`19t` report size and largest; `resize` is xterm's
  tool); nothing is wrapped again. The console's group is one size, the largest every member can
  show (UEFI's ConSplitter's common mode), chosen at power-on and kept: a smaller screen makes it smaller only while it's in the group. Tests that look at pixels size the console 50×16 first
  (`TestPrograms.READABLE`): sub-pixel text is flaky to count.
- **Each tier's font** (`TerminalFonts`): tiers 1 and 2, whose cells are big, draw in Unifont
  (Minecraft's `uniform`, finer magnified); tier 3 on a block's face, small cells, in the default
  font. In a screen's view text is crisp: drawn at a whole number of screen pixels a texel (a
  bitmap font magnified by a fraction is uneven blocks), in Unifont whenever its texels can be a
  pixel or more, tier 3's too (`TerminalFonts.forView`). The grid is sized from the font (`TextGrid`).
- **Each tier's glass and white** (`ColorDepth.glass`, `white`): a real screen is never pure black
  or white; the defaults (pure black and white, as a theme recolors them) show as the tier's (tier
  2 a CRT's cool near black and white, tier 3 a charcoal and a paper white), every other color as
  it is; the block textures' glass matches.
- **Attributes as each tier's model showed them:** bold is the cell's (`TextBuffer.BOLD`, in the
  foreground's top byte, so it goes wherever the color goes) and drawn in the bold font; tier 1, a
  VT102 with one phosphor, shows intensities instead of colors (bold full, normal a little less,
  reverse video a lit cell with dark text: `ColorDepth.glow`).
- **Tier 3 draws sixel graphics** (a VT340's: `DCS q`; its Device Attributes say `;4`; lower tiers
  skip them). A picture lives in the cells it covers, a 6×12 tile of pixels each
  (`TextBuffer.TILE_*`): it scrolls, moves and is saved with them, text over a cell replaces its
  tile, so a screen holds at most a screen of pixels. Tiles go to players run-length encoded
  (`Tiles`), and their games draw them as one texture a screen (`PixelLayers`), rebuilt only when
  pictures change. DECSDM (`?80`) keeps a picture from scrolling (the console's repaint uses it).
  `/usr/bin/vtdemo.lua` shows every tier's colors and a picture.
- **BEL rings the terminal's bell** at its block (`TerminalBell`, a sound from `scripts/art/bell.py`);
  bells closer than 200 ms ring once (xterm's bellSuppressTime: `\a\a\a` is one beep).
  It rings for input dropped with its `data` full too (a PC's beep, Linux's IMAXBEL; the user's,
  2026-12-29), never for keys at a computer that's off.
- **Paste** (Ctrl+Shift+V, Shift+Insert in a screen's view; Ctrl+V stays ^V): the clipboard as typed,
  new lines as Enter, but no control characters or ESC (a paste can't fake its end or send
  sequences); with bracketed paste on (mode 2004) it comes wrapped, and readline turns that on while
  it reads a line (as bash does), so a multi-line paste goes into the line and runs only at Enter.
- **UTF-8, every tier** (the user's): the terminal decodes the bytes programs write (bad ones
  U+FFFD); a cell holds a code point, a wide character's right half `TextBuffer.WIDE`, combining
  marks on their cell; widths are wcwidth's, each code point its own (xterm's, not grapheme
  clusters), from `/usr/share/wcwidth` (scripts/data/wcwidth.py), the one table the terminal
  (`CharWidth`) and mcos (`lib/wcwidth.lua`, readline's cursor) read, so they agree. A row as text
  is its cells, a character and its marks each: saves and players' copies carry it. Typed text and
  pastes go as UTF-8. DEC's character sets (G0/G1, SO/SI, the line drawing, the UK set).
  Box drawing, block elements and braille are drawn by the terminal itself (`CellGlyphs`, shapes
  read from the characters' Unicode names), in whole pixels filling their cells, so they join.
- **The mouse is xterm's** (the user's: as a real terminal, switched on by a program's DECSET):
  9, 1000, 1002, 1003 and SGR's 1006, the decoder's modes (saved with it); the screen view sends
  what the mouse does over the glass, by cell (`TerminalMousePayload`), and the terminal reports it
  as asked, or with none tracking, the wheel scrolls back.
- **The server's decoder is the only one:** only changed rows go to players (the user's: with a
  client-side decoder, a client-only bug could show what the server never decoded).

### Disks

Disks in hfs mode serve files themselves (like 9P): real host files in the world save, so players
can look at them. A handle never holds a host file open: writes buffer and commit atomically at
close (power lost before close loses them). Its I/O stays on the server thread, as it's fast (a
15 MiB commit 7 to 21 ms, a Disk Station's 15 MiB clone 5 ms, a format 1 ms; no fsync, the page
cache takes it), under a tick. **What writes much is an action** (the user's: no device's call waits): a
file's `close` (its result in the handle's own `actions`, the handle gone once it's read; it always closes, the user's,
  2027-01-01: one that couldn't write leaves the file as it was, and what was written is gone) and `setMode` answer a
number, and the host does the work as it's given, so its result is there at once, and a program never has to
know that; mcos's `sys.close` waits for it (`hfs.lua`'s `flush`). What has its answer already (`read`, `stat`,
`list`, `mkdir`...) gives it: a result would cost every read a second call. A file's time is the world's (game time, 50 ms a tick), never the host's,
set as it changes and kept in the host file's own modification time (its one home); an image copied
onto a disk gets the time it was copied. Paths never leave the disk's folder, and are UTF-8 (a name that isn't is refused), the host's files named in their text, so a world saved on one host works moved to any other (the user's, 2026-12-29). Symbolic links are
CIFS's Minshall+French `XSym` files, never host links (one could point out of the save); the disk
never follows them, the OS's VFS does. A raw disk is read and written at any byte offset (`read(offset, n)`,
`write(offset, data)`), the user's call over real disks' sectors (sectors don't make programs
better); an hfs disk refuses those, its filesystem owning it. A raw image ends where its data does: past
it are zeros. A disk's format lives on its item (`ModComponents.DISK_FORMAT`, read and written
through `Disk.formatIn`), its one home, so its tooltip can say it. mcos's files are copied onto a disk once, when it's first
made: a world's disks keep their old mcos; tests copy afresh.

### The Disk Station

A dock for disks (`DiskStationBlockEntity`, its device `DiskStation`), to format, wipe, clone and
install them without crafting a disk alone, as a drive duplicator does. Its target disk is the one
it works on; its source, optional, is only read (a forensic dock's write blocker), for cloning. Both
disks, and the station itself, are on the bus of the computers wired to it. Every action is a method
and a GUI switch alike: format (hfs), wipe (raw), clone, install
mcos (formatted, then the mod's latest), update mcos (the mod's files written over, `/etc` too: an
update is how a player fixes an install). An action is paid from the bus's power while a running
computer supplies it, else from its battery, checked first, then paid in full before it starts (the user's, 2026-12-31): a refusal
is free, a copy that fails part way stays paid. A robot's hand and a crafting card's moves cost nothing refused
either (`BusPower.paid`). Disks go in and come out by hand, in its GUI; a switch is dead until the disks it needs are in. A
clone takes the source's format, refused when it doesn't fit (a raw disk only onto a tier as big). Its
actions are a device's as any (a number, a result in `actions`, done as they're given). It has no tiers, and `install` is
mcos's alone, with no names (the user's, 2027-01-01). What's pressed in its
GUI is one too (the user's, 2027-01-01: a click is another way to give an action), so a press is refused while the
results are full. Its
recipe uses a disk up, and that disk's files go (`DiskUsingRecipe`, as crafting a disk alone does).

### mcos

- **mcos follows Linux.** The kernel owns every resource and runs only on its own coroutine;
  programs reach it only by syscalls (`sys`), never `board`. Every process starts in `/lib/ld.lua`
  (ld.so and crt1); `/bin/lua` is just Lua's interpreter. Commands are programs in `/bin`; the
  shell holds only shell behavior; line editing is a library (`/lib/readline.lua`). Behavior copies
  Linux/POSIX/GNU, saying where it can't. From OpenOS's experience: no lazy loading of libraries
  (splitting cost speed, complexity and memory) and no legacy compatibility.
- **The shell and line editing behave as bash's** where shells differ (the user's pick, over zsh's
  and fish's): keys typed ahead are echoed by the tty where the cursor is, then the prompt and the
  line follow on that row (`cat/ $ cat`, not a fresh row); readline's keys are GNU readline's
  defaults with bash's usual bindings (Ctrl+Left/Right move a word). readline asks the terminal
  where its cursor is (`ESC[6n`) before drawing, so it draws from where the prompt really is.
- **mcos's interfaces are Linux-shaped; the devices' are for anyone:** devices speak tables
  (methods, events, reports), and mcos gives them as Linux's drivers do: an ioctl's arguments and answers as they are, bytes where a
  device has bytes, and its state as text in `/sys`, a small file a value, never Lua syntax (the
  kernel loads no user-space library). A device with a state has a driver
  (`lib/modules/drivers/<type>.lua`, found by its type) saying which files and from which method's answer: a redstone
  card's `front/level` and `front/powered`, the second writable.
- **The board never waits; waiting is mcos's, and a file's setting** (the user's, 2027-01-01): only drivers
  touch the board; bytes go through `sys.read` and `sys.write`, a device's commands through `sys.ioctl`; each
  waits by default, as on Linux, and never on a file set `O_NONBLOCK` (`sys.fcntl`, or `sys.open`'s flags; the open file's, so
  whoever shares it has it too). One place turns a call that would wait into its errno (`unwaiting`, `init.lua`), so no
  driver knows of the flag but one whose errno is its own. Libraries (`io`, `http`, `devices`) are
  convenience over those, always waiting: what most programs use, and what the manual shows first.
- **Every device has a `/dev` file, and it's the device's API** (the user's call: no kernel device
  library): `/dev` is flat, `console`, `tty`, `null`, `zero` and a node for each
  device by the kernel's name, and its ioctls are the device's methods by name
  (`sys.ioctl(fd, "setStrength", 4)`, in any open mode, with the arguments given and no more; a method
  answering nothing gives `true`, so one whose
  answer is "none" (a missing path's `stat`) says nil; an answer that's a handle becomes a new
  descriptor of the caller's, as KVM's `KVM_CREATE_VM`, closed with it: no code for the internet card;
  a method only the kernel can use, a disk's `open`, isn't offered, its ioctl a method the
  device hasn't and `/sys` not listing it, the kernel's `KERNEL_METHODS`), so
  nothing mcos makes up stands for a device's method (no invented `SIOC*`). One ioctl beside them is the kernel's,
  for the device's queues, named for V4L2's (`VIDIOC_DQEVENT`): `next([queue[, n]])`, the next item (no name: any queue's, in
  `seq` order), waiting for one. There's none to choose queues (the user's, 2027-01-01): an item says what it is, and a poll names
  the queues it's for. Its file is ready for poll (`PRI`) while a queue has something (of those a
  poll names, when it does: `{PRI = true, queues = {"actions"}}`, the user's, 2027-01-01). **Polling
  takes nothing:** what a poll found is the file's to give the next call. A queue only the kernel reads
  (a network card's `data`: sockets are its door) isn't offered (`KERNEL_QUEUES`). **`sys.read` and
  `sys.write` work only where a device has bytes** (the user's, 2027-01-01): a terminal, a raw disk, the EEPROM's image (written
  whole at close), a sound card (written), a request or a connection; `EINVAL` elsewhere, as on a Linux device whose
  driver has neither. No text is made up for a read, and no line written to `/dev` is a command: a program gives devices commands by
  ioctl or `devices`, and there's no program for it (the user's). **One door a command** (the user's, 2026-11-03): no device
  method stands for others (a `set` taking an action table, a `get` repeating another's answer),
  so a result's `event` is literally the method called, always; events no method caused have their
  own names (robotics' `notice`), never a method's (the user's, 2026-11-06: a hard rule, kept by
  convention, not code: an `event` naming a method means that method caused it; a network card's
  frames are `send` and `broadcast` by the method that sent them, a frame that came `arrived`). A disk's node
  (`storage0`) is its bytes, as a block device's: read, written and sought by byte offset (its raw
  methods); an hfs disk's refuses (`EMEDIUMTYPE`, the user's call: Linux would let a mounted disk's
  bytes be read). Any device's file
  opens to read, to write or both; one open only to write is no reader of its queues. A
  log is a device's own lossy queue (a NIC's traffic, the internet card's requests: the user's, 2026-11-06), so nothing grows; a NIC's
  frames are read through sockets.
- **The computer's power is Linux's `/sys/class/power_supply`** (sysfs.lua, from `board.power`): a
  battery a bay (`BAT0`...) and the case's store (`case`, a UPS), Linux's files and units (µWh, µW: a
  unit a tick is a watt); `status` by the store's trend against a reading at least a second old.
  A battery's news is inotify's `MODIFY` of its `capacity` (Linux's is udev's), read from the board only while it's watched;
  `case/sensitivity` is the board's setting, mcos's own file.
- **`/sys` makes devices learnable in the game** (the user's): Linux's `/sys/class` tree, a
  directory a kind, a device by its `/dev` name, its attributes a file each (type, id,
  path, label, its driver's), `queues/` a directory a queue (`lossless`, `capacity`, `used`, `doc`: Linux's
  `net/eth0/queues/`) and `methods/` a file a method, its arguments and what it does, from its `@Method`
  doc (so a doc begins with its signature: `walk(forward[, right]): ...`). It's for convenience, and needn't do all a device's
  API does (the user's): an attribute that's a setting is set by writing it, any other refuses (`EACCES`); **a line written to a
  method's file calls it** with the line's words (numbers, `true` and `false`, else text; quoted, one argument), waiting its
  turn, its results left to the device's queues; one that takes a table refuses the words, as the device says. A doc says what a method
  does, never how long it takes or how fast it goes (the user's, 2026-10-29), nor does the manual
  (`.agents/DOCS.md`): timing is the mod's to change (settings, other mods' recipes), so a program
  waits for an end, never for a time. No `/sys/devices` tree:
  the bus is flat (`sysfs.lua`). `/dev`'s names coming and going are inotify notices
  (`CREATE /dev/charger0`, udev's way), so a program waits for a device as for a file.
- **Buffered devices** (the user's design, 2026-10-28; its spec, `.agents/BUFFERED.md`):
  a device that acts over time (`Buffered`: robotics, the crafting card, the field card, the
  redstone card, the robotic piston, the piston card; a disk and a Disk Station too, whose actions are done as they're given, so
  they're never busy; the sound and internet cards stay direct, streams with their
  own flow control) runs one command at a time; a command while one runs is refused `busy`
  at the board (the manual's layer 1, which can't wait: a board call freezes the whole program), and its
  ioctl (devfs's `command`) blocks the calling thread only until the device is free (on a file set `O_NONBLOCK`, `EBUSY`; poll's
  `OUT` says when it can take one), so more work in flight means threads; of several
  waiting on one device, which goes next isn't promised, and there's no queue (the user's, 2026-12-29:
  a program shouldn't expect determinism there; the manual says so). Its queues, `stop` and `sync` are free
  (`Buffered.free`). **`stop` is a method as any** (the user's, 2027-01-01): it ends what the device is doing,
  whoever gave it; a command waiting its turn is its caller asleep in mcos, unknown to the device, and goes once
  it's free. Nothing in mcos knows the word. **A reading of its
  state is a command, in order behind the commands given before it** (the user's, 2026-11-21: so a
  program reads what its own commands did, the same every run, never a set not yet propagated: the
  redstone card's `get`, robotics' `position`); a device may also have a live look, free, said to
  be live (robotics' `get`: where it really is, its drift). Every one has
  `sync` (the user's, 2026-10-29), free: whether its queue (one deep) is empty, as the sound card's
  OSS sync; in mcos it waits until it is and answers `true`, taking no results.
  How a command went is its result, in `actions`, read as any, its `action` saying whose it is (neither the
  device nor the kernel waits for one command's: the library's `wait` reads until it). A result is named after its method, `ok`, why (`DeviceQueues.ended`); a method that can run
  over time always ends in its result, even when done at once (an extend already out), so a program
  never has to know which. No queue, no tags, no fault state: a failure ends its own command only
  (the user's: a robot stuck on its first failure looks broken). **`blocked` is one shape** (the
  user's, 2026-11-03): `why = "blocked"` exactly, with named fields `name` (the block's registry id, `""`
  when no one block is to blame, never nil: a piston's 13 blocks, the world's edge) and `face` (the side of
  what moved that met it, the side that was hit, never the move's main way: `Obstruction`, from the
  game's collision; a robot's own face, a field's holder's frame, a piston's its own),
  wherever it's said, and only in an item: a robot's moves, a field's
  `move`, a piston's `push` and `extend` (its end at once, its cable port's side blocked by its
  cable). **`stopped` is one shape too** (the user's): always a method's end, a program's `stop()` on
  that device, never a notice. Each is built by one Java method (`DeviceQueues.blocked`, `stopped`,
  `drifted`), and `ended` refuses them, so no device can build them another way. A stopped,
  blocked or drifted end carries **`call = {args, progress}`** (the user's, 2026-11-03): the
  command's arguments as the program gave them (the board records them as the command starts:
  `Buffered.called`), and how far it got, in their terms (a walk's `{forward, right, up}` done, a
  craft's crafts done, never its items). **`lost`, one shape** (the user's, 2026-11-04): what a command acted on is
  gone, `{why = "lost", name, id, at, call}` (`DeviceQueues.lost`; a field's own loss of what it held,
  a notice: `lostNotice`). **`unbreakable`, one shape, `lost`'s fields** (the user's, 2026-11-04):
  the game won't let what a swing acted on be broken (bedrock, a protected place's refused break),
  said by its end, never its call: a call fails only when it can't be given (`DeviceQueues.unbreakable`).
  **A craft's `missing_inputs` and `no_space`** (the user's, 2026-11-04): its grid makes nothing
  (empty, no recipe) or no room for what it makes, each `{why, name, call}`
  (`DeviceQueues.missingInputs`, `noSpace`): `name` what it was making (its last craft's, `""` none;
  no_space's, what found no room), its progress the crafts done. **A part missing is a `fault`**
  (the user's, 2026-11-04): `condition = "missing"`, `part` what (`legs`, `thrusters`, `power`,
  `robotics`, `body`, `position`, `projector`; a Disk Station's `destination`, `source`),
  `message` its words: a call refused so answers `false, {why = "fault", condition, part,
  message}` (`Buffered.missing`), and a command given again once its robot's let go and refused
  becomes its end in the same shape (`DeviceQueues.refused`, `fault`), so an answer at once and the
  result it becomes agree; a field losing power lets go, a notice (`faultNotice`). **No why is
  built another way:** `DeviceQueues.add` refuses an event with one, `ended` is a success's only, and
  every failure has its own method. A landing on its legs already is landed: `true`, ended `ok`. **Past a field's reach is `blocked`** (the user's: too far is just
  blocked), `name = ""`, `face` the side of what it holds past the edge: a move there ends at once,
  nothing moved; what it holds out of reach, it lets go, a `blocked` notice (`blockedNotice`). A
  robot's moves have no limit of their own (the user's, 2026-11-13: it goes as far as it's told;
  only pathfinding's search has a range, `robot.pathfinding_range`: a flight's way not found within it
  is blocked, a walk's way back onto its line too). **A thing's `name` is its registry id, its `id` its own UUID**, everywhere
  (the user's): a block has none, so `id = ""`; `blocked`'s block is a `name` too. **A swing breaks a
  place**, as the game's own player does (`MultiPlayerGameMode`): another block pushed in, the break
  goes on into it at its pace; another item in hand, it starts again; air there, it's `lost`. Every way a walk can't go is blocked (the user's): a step up it can't take (by the step's
  block), a drop (by air), an elevation it couldn't reach (the block under it, `down`; the air over
  it, `up`), a landing with force over no ground (air, `down`), fire or a fluid not water (that
  block), and with pathfinding no way back onto its line (`name = ""`, its face toward where it was
  going; a flight's no way there, at once, before it takes off). A move already done (an arm out
  extended, in retracted) is no failure: `true`, its end `ok` (the user's: a lit lamp lit again).
  - **A refusal always names whose news ends the wait** (the user's: one shape):
    `false, {why = "busy", id = "<id>", queue = "actions"}`, its own id, or another's when it's busy for that one's sake
    (`Buffered.blocker`: a crafting card waiting for its robot's moves), and the queue its news comes
    in (`events` for a `held`'s letting go, or a fall's landing), and a waiter waits on that. `busy` and `held` mean "wait":
    no device method fails with them (a field's target in another field is `bad_state`, `expected = "free"`); any other
    refusal (`drifted`) is a failure, and names no device.
  - **mcos asks a waiting command again at most once a tick** unless something came
    (the board's state moves a tick at a time); news its retry takes into other files
    counts as the pass's progress (`k.delivered`), so their waiters are served before an idle.
  - **A log is saved as any events are** (the user's, 2026-12-30): the operator, internet and network
    cards' entries nobody read yet outlast a save, as a save isn't a power cut.
  - **A saved program isn't a gone one:** a computer that unloads suspends its devices
    (`Device.suspend`), one that stops empties them (`accepting(false)`), so a device restored from a
    save, or still loaded while its computer isn't (a piston over a chunk's edge), has its queues
    `kept` till its program's back: a device joining a bus is emptied unless it's kept. Results and
    notices of what the program asked still go in; the world's data (keys, frames, sightings) doesn't.
    And **a command under way goes on** (the user's,
    2026-11-04): a robot's is given again as it was (its arguments saved: from where its last
    command left it, it ends where it would have, a break from as far as it had got), a craft goes
    on (what's left, done and of what saved), a redstone set waits to apply, a piston's move goes
    on, a field's hold and move go on (below); `interrupted`, one shape (`DeviceQueues.interrupted`,
    with its `call`), is only the fallback for one that can't.
  - **A field's hold has one home** (the user's, 2026-11-04): a world-saved record
    (`FieldHolds`), read by its card and its field (the field entity saved with its chunk, by the
    hold's id). A field loading takes hold again while its record is there (as soon as what it
    holds loads too) and lets go when it isn't; every way its card ends (a release, taken out, its
    computer gone, out of reach or power) deletes the record, loaded or not. Its card unloaded, the
    field acts on nothing (it heard from it a tick ago at most: `Hold.seen`), frozen in time;
    what it holds unloaded, its card still holds, a move ending `blocked` with `name = ""`.
- **What a device gives goes to every file open for reading on it, by its queues' `lossless` alone**
  (the user's, 2026-12-30): each such file has its own bounded pipe a queue, as deep as the device's queue (its `capacity`; `devfs.lua`),
  and everything is copied to all of them. A lossless queue with a reader's pipe full is taken no
  further, so its device's fills and the next action waits till that reader reads or closes, as
  `tee` does (mcos never makes lossless lossy: that would be a bug in mcos); with no readers its items
  are read and dropped at once. A lossy one's full pipe loses its oldest, counted in the same `lost` as
  the device's; it's taken only as a reader asks, so a busy sensor wakes nobody. **No queue's name,
  and no kind of device, is known to devfs**, nor who gave an action: every reader sees every result.
  A file open only to write is no reader (a method written to in `/sys` never fills anything), and a
  program that gives actions and never takes their results waits on itself. A file is given what comes **from its open on** (the user's, 2026-11-10: evdev's way, a
  sitting `evtest` shows what happens; never a backlog). Not wanted (the
  user's): results only for the file that asked, one buffer for all readers, a result slot.
- **`lib/devices.lua` is user space's convenience over `/dev`, `/sys` and inotify** (the user's;
  `sys` stays the kernel's calls): a device opened as a table of its methods (ioctls; `tostring` a
  method's doc, as OpenComputers' proxies), the bus listed, `devices.wait` for one to come,
  `devices.sync` until nothing's pending. Its calls wait. **An opened device names no queue** (the user's, 2027-01-01): `wait(sid[,
  seconds])` is how the action with that number went, `event([seconds])` the next item of any queue. Both are loops over the
  file's `next` that keep nothing: a result read on the way is gone, and threads sharing one opened device have no promise
  who gets what. Nothing anywhere knows who gave an action. The manual teaches the three layers
  side by side (the board, `sys`, `devices`: concepts/device-layers, tutorials/device-layers).
- **Threads are the kernel's tasks** (user design, 2026-10-25; Linux's, not OpenOS's): a process is
  one or more, each its own coroutine and syscall under way (one blocked leaves the others running),
  all preempted by the firmware's timer as processes are, sharing the process's globals, files,
  directory, environment and handlers (a thread's table holds its own task's fields and reaches the
  rest through to its process). Nothing is copied between them: devices are files, a device's events
  taken by whichever thread reads them (OpenOS copied every signal to every thread, and its threads
  had to yield). The main thread ending ends the process and its threads; a thread's error ends it
  alone (said on stderr, its join's). `sys.thread`, `join`, `cancel`, `gettid`, `threads`, `mutex`,
  `lock`, `unlock`; `lib/thread.lua` over them. A syscall's task is the one it's given, never "the
  one resumed last" (a blocked one is served without being resumed).
- **A signal's handler runs as its signal comes, as Linux's** (the user's, 2026-12-29), a loop making no
  syscall too: `sys.signal` takes a plain function, and the kernel runs it in a coroutine of its own, a
  frame on the thread it interrupts (a process's signals, its main thread; SIGPIPE, the one writing), as
  Linux puts a handler's frame on that thread's stack. The thread waits till it returns, the process's
  others run on; a blocked syscall then returns `EINTR`. The frame is its thread (`gettid`, its
  mutexes). Its own signal waits meanwhile and comes once; another's handler comes over it. Its error
  ends the process: the interrupted code is on another coroutine, so none can be raised in it, as C has
  none to raise. What Lua's own interpreter does for ^C works instead: the handler sets a debug hook on
  the main coroutine, and the hook raises the error there (`/bin/lua`'s REPL, `lua.c`'s `laction` and
  `lstop`).
- **A syscall doesn't end its task's turn**, as on Linux (it goes on once answered: a pipe's writer
  fills it before its reader runs). A turn ends when the task blocks or ends, a signal comes for it, the
  timer or input stops it, it called a device (the firmware began a new slice then, so its own is over;
  without this a thread giving a robot commands would keep another from running for ticks:
  `aThreadWalksARobot...`), or the timer went off while the kernel ran: **`board.expired()`** (the
  user's, 2026-12-29) says whether a slice ran out since it was last asked, a read clearing it, as
  Linux's tick in the kernel leaves `need_resched` for the syscall's end. Without it a loop whose steps
  divide the slice evenly would have the timer fire in the kernel every time, and no other process run
  (`aLoopOfSyscallsOfAnyLengthLeavesTheOthersTheirTurns`). It's answered by the host's function, no
  freeze, as it's asked at every syscall. No `board.timer` (the user's): the slice is the firmware's.
- **A program's own code can lock mcos up, and that's the program's bug** (the user's, 2026-12-29): mcos
  isn't responsible for never locking up, and takes no Lua away (`__gc`, metatables) to prevent it, as
  clever code may have a good reason for it. The host, the firmware and the world's save are safe, so
  it's no exploit. The ways known, each only if it never returns: a finalizer, which runs on whichever
  coroutine is running, the kernel's too (all the EEPROM runs is one budget group to LungoLua); a
  metamethod of a syscall's argument (`poll`'s `pairs(fds)`, `open`'s mode), and the string metatable's
  (one for the computer), as the kernel serves a syscall on its own coroutine. Not open issues; the
  manual says it (`docs/mcos/sys-api.md`).
- **`sys.poll(fds, seconds)`** is poll(2) (`IN`, `PRI`, `OUT`; `HUP`, `ERR` unasked), in `sys` (mcos's
  POSIX layer), since Lua's `io` is C's stdio; `sys.fileno` gives an io file's descriptor.
- **inotify** (`sys.inotify()`, `sys.watch`) gives Linux's notices as lines (`MODIFY /log`,
  `MOVED_FROM`/`MOVED_TO`, `OVERFLOW`), from the disks' reports turned into paths by their mounts;
  it watches paths, not inodes, and a change on a disk's host isn't seen.
- **A board call stops the whole computer till the server answers,** every process with it, so the kernel makes
  none that can't say anything new: what waits for room, a connection or an item asks its device again only on
  news (or a tick gone by), and what's written to the console is held and sent together, before any other
  device call and as a task's turn ends (`tty.send`), so the order is as it was asked for.
  (`aWriteWaitingForRoomCostsAProgramBesideItNoCalls`,
  `linesPrintedTogetherGoToTheScreenTogetherAndBeforeAnyOtherCall`)
- **What's blocked on a queue is woken by it:** whatever finds a queue empty and blocks listens for it
  (`k.listen(id, queue)`; `k.take`, for a queue only the kernel reads, does by itself), and the idle
  wait hears exactly the queues found empty: one left with something in it would end the wait at once,
  for ever (level-triggered), so what must be asked again with nothing to hear says `k.soon` (the next
  tick).
- **The kernel's log** (`k.log`, `sys.klog`; `dmesg`, in OpenOS's colors and columns, `-w`): devices
  joining and leaving, mounts, crashes, `printk`, and nothing a device gives (the user's, 2026-12-31, as Linux's:
  the queues are too busy for a log; `evtest` shows what a device gives); the last 200 (`log_entries=` on the command line), timed by the world's clock (one board call at its first entry, then the machine's tick).
  The console keeps no log of its own (the user's, 2027-01-01).
- **`evtest [device]`** (the user's, 2026-12-31) prints what any device's
  queues give, a line an item in `seq` order: Linux's, which is for input devices, made for every device. Keys are
  watched at `/dev/tty`, each going down, repeating and up (the user's: it pushes the kitty keyboard protocol's
  flags while it runs, `ESC[>27u`, which the terminal has for it; `-a`, showkey's, leaves the keyboard as it is): each goes to whoever reads first, and the console reads every terminal's, so a terminal's own
  file would show none. A watcher changes nothing it watches: `/dev/dsp` opened only to read gives the card's
  events and leaves its format and sound alone. Every device's page in the manual has a *With evtest* section
  (`docs_check.py`).
- **A device type costs no memory until used:** devfs looks for a type's driver the first time one
  of its files is opened; nothing in the kernel lists types. **A process's syscall wrappers are made
  at its first use of each** (a metatable on `sys`), so a new syscall costs nothing at boot.
- **The kernel caches the bus list, eventually correct** (as udev after a hot-plug): read again on
  the bus's events and when a call fails because the device is gone. So no `/dev` lookup makes a
  board call (a thread hop, about 50 traps). Not `board` in user space: it would save only the
  traps and lose the kernel's ownership (a fast path would grant one device to one process, as VFIO).
- **Services:** the kernel runs `/etc/rc` with sh before the console's shell (inittab's sysinit,
  BSD's `/etc/rc`): it mounts `/run` and runs `rc boot`. A service is a Lua script in
  `/etc/rc.d/<name>` (as sysvinit's are in the system's language; sh has no `if`), OpenRC's shape:
  settings (`command`, `command_args`) from which `rc` gives start/stop/status, and functions that
  replace those or add actions. `/etc/rc.conf` (`name_enable=YES`) says what starts at boot. `rc`
  starts one with `setsid` (no controlling tty, no ^C). The kernel stays init (it respawns the
  console's shell): a user-space PID 1 would stay resident for nothing.
- **Login shells** (`sh -l`: the console's, rshd's logins) run `/etc/profile`, go to `$HOME` (as
  login does), then an interactive
  shell the file `$ENV` names (POSIX's), as shell commands in the shell: mcos's profile sets
  `HOME=/home`, `ENV=$HOME/.shrc` and a few aliases. `/home` is the user's: an update of mcos never
  writes over it (`LuaScripts.HOME`).
- **ptys** (`sys.openpty`): a tty whose terminal is a program, its master end, through the same line
  discipline as a keyboard's, output bounded (a writer waits), so a remote shell only relays and the
  kernel does the tty work. `spawn`'s `setsid` gives the child its stdin's tty as its controlling
  tty when free (login_tty's step: mcos has no fork); closing the master hangs up (SIGHUP, then EOF
  and EIO). The window size is the pty's (`TIOCSWINSZ`, which sends SIGWINCH, ignored by default).
- **Sockets** (but the internet's: the internet card) are UDP and TCP over the network cards (`lib/modules/net.lua`; a frame's data starts
  with IP's protocol number), with Linux's names for interfaces (eth0, wlan0) and `SIOCGIFCONF` to
  list them; a card's settings (its wake message, its strength) are its methods, on its `/dev` file;
  no commands for them (`ifconfig`, `ethtool` have no purpose
  here; an address is in `lsdev -i`). No IP: an address is a card's.
  **UDP has no remote dependency:** a datagram's answer is the card's alone; the other kernel never
  answers one (no ICMP), and drops what has no socket or no room, as UDP does. A full socket never
  holds frames back in the card (the sender's answer would hang on a program's pace).
  **TCP is TCP's shape, kept small for cards that never lose a frame** (the user's, 2026-11-26):
  sequence numbers and acks, a receive window, SYN/FIN/RST. What a card took arrives, once and in
  order (a frame goes into the other card's ring as it's sent), so nothing taken is sent again: no
  retransmission timer, no reordering, no duplicates. Only what a card refused is tried again: a
  segment refused busy (flow control), soon, from where it was, so it keeps its place (an ack and
  an RST too); a SYN no card took, for a while, then EHOSTUNREACH (ARP's time). Once open, a
  segment no card was there to take ends the connection at once with EHOSTUNREACH (as Linux
  reports a peer gone with a host unreachable; ECONNRESET is the peer's RST); a peer that stops
  reading holds the sender in a zero window, with no timer and no probes (its window update is a
  segment as any, so it can't be lost). A socket its program closed reads nothing more: data that comes
  for it, or that it left unread, is answered RST, as Linux does (the peer's writes then fail EPIPE).
  No keepalive (an idle connection to a peer gone waits, as
  Linux's does), congestion control or TIME_WAIT. Its timers run from kernel hooks (`k.timer`,
  `k.service`, `k.raised`), so the kernel knows nothing of TCP.
- **rsh, rshd, rcp:** the user's psh done again, named for Berkeley's r-commands because it has what
  they had: no passwords, no encryption. `rshd` is a service, off until enabled; each connection
  runs `rshd -s` with the connection as stdin (inetd's way): a login on a pty, or a command on pipes.
  One TCP connection, framed both ways (`lib/rsh.lua`), so output, errors and the exit status stay
  apart (BSD's used a second connection for stderr and never sent the status). A host is its name
  (`hostname`: set in `/etc/hostname`; unset, the first card's address), a card's id, or a unique
  prefix, found by a UDP broadcast probe on port 514 that rshd answers with its name (asked once:
  the networks don't lose frames, and asking before rshd is up is the asker's mistake, the user's
  call; no retries to hide it). `--scantime` says how long its answers are waited for, `--first` takes the first
  that matches (the user's, 2027-01-02; `rcp` passes both on). `rcp` is rsh
  running `rcp` there (`-t`, `-f`), every file over the one connection in BSD's own protocol; a name sent is
  one of the target directory's, never a way out of it (`rcpTakesNoNameThatLeavesItsDirectory`).

## Easy to miss: a change that needs another

- **Mod code goes in `common`**, unless it can only be written against a loader: then behind
  `Platform` (implemented in `FabricPlatform`, `NeoForgePlatform` and the tests' `TestPlatform`) or
  in a loader's entry point calling a common hook. `common` can't see a loader's API.
- **A new packet** goes in `ModNetwork`'s lists (a client handler in `ModNetworkClient`); **a new
  game test class** in `GameTests.CLASSES`. Nothing else registers them.
- **A new setting** gets its default in `Defaults` at the path its key names, with a comment; a
  `Setting` in `ModConfig` under its group's comment; and a row on `docs/settings.md`.
  `ModConfigTest` fails until all three agree. No other manual page gives its value: they link to
  the settings page.
- **A new failure is a why with its own builder** (`runtime/Failure` for a refusal, `DeviceQueues` for
  a result or a notice), every field required (there's no other way: `Result.fail` takes only a `Failure`).
- **A new word in an answer or event** (a field, an own-news `event`) goes in `.agents/FIELDS.md`
  with its meaning: `FieldDictionaryTest` scans the devices' sources and fails until it's there.
- **A new cabled block's entity** holds `CablePorts`, and `Cabling` learns its ports and kind; a `BlockName`, its device's label (`labelIn`), and `minecraft:custom_name` in its loot table.
- **A new device with something to give** says its queues (`Device.queues`: a `DeviceQueues`, each lossless
  or lossy, with its doc) and their `lastBus`, a row in the queues' table (`docs/concepts/queues.md`), a stimulus in `DeviceInterruptsTest`; **a device with a
  state** gets a driver (`lib/modules/drivers/<type>.lua`): its files in `/sys`, those that are settings writable.
- **A new block that holds devices** gets: `Cabling` (its ports, and its kind for the walk), a branch
  in the case's `scanCables` (its devices on the bus; those behind its own device name it as their
  host), its devices' `saved()` state saved with it (`DeviceSave`; a device made only once its level
  is set, a Disk Station's disks, takes what its load read then: `DeviceSave.read`, `restore`), a
  loot table keeping its contents, the pickaxe
  tag, its language entries, and its art from a script.
- **Work for the server thread is always queued** (`MinecraftServer.schedule`), never handed to
  `execute`: once the server is stopping, `execute` runs the task on the calling thread (a CPU's),
  which then touches the world off its thread (a stopping server deadlocks on it).
- **A test opens a menu or sends as the mod does** (`ModMenus.open`, `ModNetwork.send`,
  `GameTests.serverPlayer`): the loaders need their part.
- **A change to the EEPROM's own program** (`lua/eeprom/boot.lua`), or to what it gives what it boots, updates its
  page, `docs/hardware/boot-manager.md`, written for any OS (the user's, 2027-01-02); mcos's own words on the command
  line are `docs/mcos/boot.md`'s and `efibootmgr`'s man page's.
- **A change to an mcos program** (`lua/mcos/bin/<name>`) updates its man page
  (`lua/mcos/usr/share/man/man1/<name>.1`); a new program gets one (options, behavior, exit
  statuses, NOTES where it differs from GNU), using only the macros `/bin/man` supports. A test
  renders every page, and `scripts/docs_programs.py` regenerates its page in the manual
  (`docs/programs/`). **A program's header comment is its spec:** keep it true.
- **Data files under `lua/` that aren't Lua** go under a `share/` folder, mcos's `/home` or its `/etc` (settings,
  sh scripts; `/etc/rc.d`'s services are Lua): `LuaScriptsTest` compiles every other file as Lua.
- **Textures and sounds** change through their script in `scripts/`, then regenerate.
- **A decision** goes in this file when it's made; **an idea not built yet** in `.agents/PLAN.md`;
  **an open item** (a bug, a gap, a pending decision, an unknown) in `.agents/ISSUES.md`, and out of
  it in the commit that resolves it.

## Pitfalls

What's easy to get wrong here, and why, each with the test that catches it:
- **Check a game API in the plain game's jar** (Loom's `minecraft-common-deobf`), not NeoForge's
  patched one: common code is built against the plain game (`onAddedToLevel` is NeoForge's).
- **A mob's speed is squared:** `Mob.setSpeed` makes it the forward push too, so a mob moves as a
  player at its speed's square (`BotGolem.WALKING_SPEED`). (`itWalksWhereItsTold...`)
- **A host that shows a changed power state sends its board's state:** the board doesn't then (a
  case's block update carries its block entity); a golem's entity data doesn't.
  (`BotGolemClientGameTest`)
- **A poll takes nothing:** what a poll has to take to answer is the file's to give the next call.
  (`pollingADeviceFileTakesNothingAReadWouldGive`)
- **An ioctl passes exactly the arguments given:** `table.pack(arg, ...)` adds a nil, and a
  method can tell nil from left out.
- **News is pending until the program looks:** interrupts are level-triggered, so news a device
  raises once and doesn't hold pending is lost if nothing waits at that moment. A read that blocks has
  looked at nothing. (`theLogProgramKeepsEvery...`, `aProgramWaitingForTheCardsLog...`)
- **A call answers for its own news only:** a device's news stays pending till what it's about is taken;
  another call on the device never clears it, or its reader never wakes.
  (`aLogEntryStaysPendingTillItsTaken...`)
- **"None" isn't "done":** a method that answers nothing gives `true` through an ioctl, so one whose
  answer means none says nil (`Result.ok((Object) null)`). (`aMethodWhoseAnswerIsNoneSaysNil`)
- **A write up to PIPE_BUF is atomic** (POSIX's, as Linux keeps it): a pipe that takes what fits and
  waits with the rest mixes two writers' lines. A write of at most PIPE_BUF bytes waits until all of it
  fits; a larger one may be split. And a file polls `OUT` only when a write wouldn't wait (a pipe with
  PIPE_BUF free, a pty whose master isn't full): a buffer's poll and its write agree.
  (`aWriteUpToPipeBufIsNeverSplit`, `aPtysTerminalEndIsntWritableWhileItsMasterIsFull`)
- **Never drain and refill a bounded queue another thread fills:** keep what's left of an item
  beside the queue. (`readsSmallerThanAPiece...`)
- **Edit by matching text, never by line numbers:** an earlier edit moves the lines.
- **A bitmap font magnified by a fraction is blocky:** snap its scale to whole pixels a texel, and
  test at a player's window (1080p), not only the test window's 854x480. (`CableClientGameTest`)
- **Creative puts a placed stack's count back** (`ServerPlayerGameMode.useItemOn`): an item that
  must be used up is taken out of the hand; and placement is tested through the server's game mode,
  not the item's `useOn` (a mock player isn't creative unless its abilities say so).
  (`placingAPickedUpComputerInCreative...`)
- **An ignored signal stays ignored across spawn** (as across exec): a caller ignoring ^C while it
  waits (`os.execute`, as `system(3)`) gives its child SIGINT back (`sys.spawn`'s `default`), or the
  command can't be stopped. (`controlCDuringOsExecute...`)
- **A device's file is given what comes after its open, so a test's event comes after it:** an event made before the
  program opens its file is never read. A test makes its event once the program waits, or keeps the
  stimulus going till it's read (a pig stepping back and forth, in reach).
  (`mcosReadsAMotionSensorPutInWhileItRunsAsAMobMoves`)
- **A test's mob stays where the test puts it:** a mob with its AI wanders, and a teleport has no
  collisions, so stepping a wandered mob can put it in a wall, where it suffocates. A mob a test places or
  steps has no AI (`setNoAi`), and steps between places of the test's own.
  (`mcosReadsAMotionSensorPutInWhileItRunsAsAMobMoves`, `aScanSeesTheSixSpacesRoundItAtOnceInItsOwnFrame`)
- **A test types only once the program waits for it:** keys typed during an earlier read are that
  read's (a program says it's ready with a file). (`rawReadsWaitAsVminAndVtimeSay`)
- **A buffer fills on demand, not only on its cadence:** a pad whose battery fills its buffer only once
  a second charges nothing for up to a second. (`aBatteryPutInChargesAtOnce`)
- **A menu's contents come after its screen opens:** a layout made in `init` from what the menu
  holds (a crafting card in a slot) sees an empty menu; lay out again when what it depends on
  changes. (`BotGolemClientGameTest`: the crafting panel in the bus panel's place)
- **A loader's event may come on the network's thread** (Fabric's disconnect does): work for the
  render thread (textures, sounds) goes to the client's thread (`Minecraft.execute`). Timing-bound,
  so no test catches it reliably: look for it in the client test's log.
- **An item's data component is immutable and compares by value** (records, strings,
  `ItemContainerContents`), never an `ItemStack`: NeoForge refuses one when it's set, and Fabric doesn't
  check. Items on an item go in an `ItemContainerContents` (`ModComponents.HANDS`).
  (`aPlayersHitPicksItUpWithItsParts`, on NeoForge)
- **A table that reads through to another must not read through what's its own:** a thread's task
  fields, unset, would read its process's (`__index = p`), so its main thread's wait, or its pending
  syscall, would look like its own. Own fields answer nil when unset.
  (`aThreadStartedWhileItsMainThreadWaitsRunsAndFinishes`)
- **A read of something the firmware has never goes to the server:** a call to the server thread costs a
  tick, so a loop reading the time through one runs a tick a read, and its timeouts come late. The clock
  (`board.uptime`) is the firmware's. (`McosTest.readingTheClockCostsNoTicks`)
- **A call answered without the server isn't a safe point:** if one gave its caller a new slice, `while
  true do board.uptime() end` would run for ever with no safe point, the world's save (which waits with
  no timeout) would hang the server, and a kernel's timer would never stop such a process.
  (`aSaveComesWhileAProgramOnlyMakesCallsTheServerNeverSees`)
- **A trend needs readings apart:** one look at a file reads it several times (a stat, an open), so a
  store's last reading is always a moment ago. Compare against one at least a second old.
  (`sysShowsThePowerSupplies`)
- **Compare a view's tabs by lane, not identity:** `SideTabs` makes its tabs afresh at each call,
  so `tab == open` is never true. (`BotGolemClientGameTest`: the crafting tab ringed)
- **A power press can end in an abort at once** (no EEPROM, a program returning in its first turn):
  the light shows what the press came to, from the board (`BoardAssembly.pressPower`, for every
  holder), never "on" for an `ON` press. (`cpuWithoutEepromAbortsAndItsLightBlinks`,
  `aProgramReturningAsItStartsShowsItsAbortAtThePress`)
- **A file's readiness counts the events it holds:** a poll that takes its device's events into its own
  copy lowers the device's line, so readiness that comes only from the kernel's news never comes.
  (`theTallyCountsWhatBothSensorsSee...`, two threads on two sensors)
- **`a and b or c` gives c when b is false:** write the branch out when b can be false, as a poll's
  readiness can: nil ("no answer of its own") in place of false makes it ready for ever.
  (`theDoorOpensOnAPress...`)
- **A test's server ticks at the computer's pace** (`TestServer.awaitHost`), every computer's in the
  test: a loop ticking by itself runs a starved computer's clock ahead of its code on a loaded host, so
  timeouts expire early, and bugs hide. (`rshFindsAnotherComputerByAPrefixEveryTime`)
- **What a device holds open for a file closes with the file:** an internet request is a connection
  nothing else ends, so one a process leaves open would hold its card's place for good. A handle a
  device answers is a descriptor of the caller's, closed as any of a process's is.
  (`requestsAProcessLeavesOpenCloseWithItsFile`)
- **A wait for ever wraps round:** a deadline is now plus its length, and `Long.MAX_VALUE` ticks
  added to now is in the past. Saturate a deadline at the end of time.
  (`RuntimeTest.callsAreImmediate...`)
- **A field with nothing to say is put with its none, never left out** (`if (label != null) put` leaves
  a key that's sometimes missing): put `""`. (`aDiskWithNoLabelHasAnEmptyOne`,
  `eachDeviceSaysWhatItIs`)
- **What a program can't use isn't offered, and is refused before the call, never after:** refusing only
  the answer leaves the call's work done (a disk's `open`: its file made, its handle open). A method only
  the kernel can use is in the kernel's `KERNEL_METHODS`: not in `/sys`, its ioctl a method the device
  hasn't. (`aDisksOpenIsntOfferedThroughItsFileOrSys`)
- **Taken is what a card did with a frame:** a frame is taken only when it's delivered or acted on;
  anything else is refused, with why. A powered-off card listening for its wake message refuses every
  other frame, or a TCP connection to it waits for ever.
  (`aFrameHoldingTheWakeMessageTurnsItsComputerOnWhileItsOff`,
  `connectingToAnOffCardListeningForWakeReturnsHostUnreachable`)
- **A program's strings are bytes; text is UTF-8 in them:** a device's arguments reach the host a
  char a byte (ISO-8859-1), and so go its answers, so text kept as given is garbled, its length in bytes.
  Text the host keeps or gives as text goes through `ProgramText`: `text` as it comes in (not UTF-8:
  refused), `bytes` as it goes out: an hfs disk's paths too, so its host files are named in their text.
  (`aLabelIsTextOnItsHomeAndItsLimitIsInCharacters`, `aCommandAndWhatTheGameSaidAreTheProgramsUtf8`,
  `aPathIsUtf8AndItsHostFilesAreNamedInItsText`)
- **What ends a process never runs its code:** closing a coroutine that yielded runs its pending
  `__close` on the kernel's coroutine, and saying an error through its `__tostring` runs that there too; one
  that loops hangs mcos. An ended task's coroutine is dropped where it stopped, never closed, and its error
  is said without its metamethods (`errortext`). (`aProcessKilledWhileItHadYieldedRunsNoneOfItsCode`,
  `aThreadsEndRunsNoneOfItsCodeInTheKernel`)
- **A request given up is taken back:** a program's debug hook can raise an error between a syscall's
  request and its trap, and a request left on the task is made at the process's next stop. What leaves a
  request and stops takes it back however it's left: `sys`'s wrappers close their task
  (`local me <close> = running`). (`aHooksErrorLeavesNoCallToBeMadeLaterAndItsOwnCallsAreItsOwn`)
- **Data that comes by two ways keeps its order only where they meet:** after a load, a wait's answer
  brings keys typed since, and the program's ring holds those the save kept: the older way is emptied
  first. A rare failure is a real order of events till it's shown not to be, and its test makes that order
  on purpose. (`whatsTypedRightAfterALoadComesAfterWhatTheSaveHeld`)
- **A thing made two ways is closed two ways:** an accepted socket and a connected one have one function
  that closes a connection (`net.lua`'s `shut`), so a fix to it reaches both.
  (`whatNobodyWillReadIsAnsweredReset`)
- **A relay never waits on one side only:** writing a command's input while the command waits for its
  output to be taken, each end waits for the other for ever. A relay writes only where there's room
  (`rshd` polls `OUT`), or gives each way a thread (`rsh`, as BSD's forked), and reads to the end before it
  closes. (`rshOfACommandThatWritesMuchBeforeItReadsGivesAllOfIt`,
  `rshOfACommandThatLeavesItsInputUnread...`)
- **"There's no such thing" is a fact to look up, as any:** before a page, or an answer, says what the
  mod can't do, grep for it. (`everyKeyUpAndDownIsSaidAndTheKeyboardGivenBack`)
- **A thing in two blocks breaks as one:** a robotic piston and its arm do what vanilla's own two-block
  things do (a piston's head: `affectNeighborsAfterRemoval`, `canSurvive`), and the block's own moves say
  they're a piston's (`UPDATE_MOVE_BY_PISTON`), so only a break breaks. (`anArmBrokenBreaksItsPiston`,
  `aPistonBrokenTakesItsArms`)
- An hfs file shows its writes only at close: watch a file a program keeps open on `/tmp` (tmpfs).
- Typing more than a terminal's `data` holds at once in a test (`Terminal.INPUT_CAPACITY`, 1024 bytes) drops the rest: split lines.
- Lua 5.5 for-loop variables are constants (a compile error when the script loads: `LuaScriptsTest`
  compiles every script). A `]]` ends a `[[...]]` string: use `[=[...]=]`.
- mcos's `io` is C's stdio: `file:read(n)` is `fread`, which waits until it has all n bytes or the
  end. A program passing a stream on (a device's events, a terminal) reads the descriptor
  (`sys.read(file.fd, n)`: what's there now, as `read(2)`), as `cat` does.
- Lua inside a Java text block is unescaped twice (Java's, then Lua's): use long strings
  (`[[\d]]`) for patterns, and capture a test program's stderr (`2> /err`) to see why it failed.
- A class in the mixin package can't be loaded as an ordinary class (Mixin reserves the package):
  helpers the mixins call live elsewhere (`entity/GolemFear`), and each mixin is its own file.
- **What's taken while blocking may be what the wait is for:** a command refused busy takes the
  device's results into its files before it blocks, and those can hold the running command's (it came
  between the refusal and the look), leaving nothing to raise the interrupt. A command whose blocking
  took anything asks again before it blocks. (`aCommandWhoseWaitEndedAsItWasRefusedRunsAtOnce`)
- **Two devices sharing one busy state need one wake:** a device busy for another's sake (a crafting
  card, while its robot walks) names it, and the waiter hears that one; its own line never rises.
  (`BufferedWaitsMcosTest`: the robot and its card)
- **"As a player does" is the game's whole path:** a player's break begins with a hit (`handleBlockBreakAction`: the block's `attack`, the
  held item's `onHitBlock`), so code that goes straight to the breaking mines a dragon egg. Read what the game does from the
  click on, each time it begins (another item in hand begins again). (`aSwingHitsABlockAsAPlayersBeforeItBreaksIt`)
- **A wait's reason is reserved:** mcos waits on `busy` and `held` from any device (`EBUSY`), so only refusals
  that a device's news ends say them. (`whatAnotherFieldHoldsCantBeCapturedAndSaysSo`)
- **The game saves what an entity's movement set:** a golem saved mid-step has its gravity off (its
  walk's doing, or a field's), and would load floating, never on the ground. What a move sets is put back
  at a load and a freeze. (`savedMidWalkItLoadsWithGravity`, `heldMidWalkAndLetGoItThawsAndItsWalkEnds`)
- **An entity's first look at the world comes at its first tick:** a golem just placed isn't on the
  ground yet, so a fall needs it to be going down. (`itTakesFromAChestAndPutsBack`)
- **A close that must send can't block after its descriptor's gone:** a file's `flush` runs first,
  waiting with the descriptor still open, and every way a file is closed goes through it. An ending
  process's files are flushed first, as Linux's exit does, and it's a zombie once they
  are (SIGKILL drops what's left). (`aCloseWhoseDiskCantWriteItFails`)
- **A golem resting on its own legs is on the ground:** `fly()` takes off where it stands, its torso
  on its legs (solid), so `onGround()` stays true while it hovers. Whether it stands asks `standing()`
  (on the ground, thrusters off). (`shovedInTheAirItSaysSoAndStaysWhereItWasPut`)
- **A walk keeps it off the game's ground:** its steps move it with gravity off, so the game's
  `onGround` goes false, and right after a walk it would look to be falling, and pushable. A walk's end
  puts it on the ground (`endWalk`); `standing()` counts a walk as standing.
  (`twoGolemsWalkingIntoEachOtherAreBothBlocked`, `aPigInItsWayIsShovedAsideAndItWalksOn`)
- **What no program asked for moves nothing a program's commands go from:** only a command's end or a
  stop does. So a robot lands from a fall off its spot: the fall's end marks its drift said, or the shove
  watch takes it for a shove; its landing is said only for a fall whose start was said; and a drifted
  command reads its drift before it begins (a command running has none).
  (`aFallIsSaidAsItBeginsAndAsItLandsAndWhileItFallsItsBusy`, `aFallLeavesWhereItsLastCommandLeftItTillAStop`)
- **A robot body's `stop` is its board's reset too:** power-on stops it (`accepting(false)`) while a golem
  just placed is still settling. What a program's stop means goes in the device's `stop`, never the
  body's. (`aFallLeavesWhereItsLastCommandLeftItTillAStop`; the hands tests' first commands)
- **An API shape nobody asked for is a spec departure:** a `set(action)` dispatcher is a second door into
  every command, and its results are named after an action table, not the method called; a `get` that gives a
  call's last answer again is another. A `/dev` file's text is its driver's to map onto the methods; a
  device's API grows only by what's asked for. (`OneDoorTest`)
- **An answer at once can become an event:** a command taken while its robot is held is given again once
  let go, and its refusal then is its end. A refusal that can be given again has its result's shape (a
  `fault`, `DeviceQueues.refused`), and no why is built but by its own method (`DeviceQueues.add` refuses
  one, `ended` is a success's). (`whatItNeedsMissingIsAFault...`, `aTurnTakenWhileHeld...EndsDriftedOnce`)
- **A host's error text is the host's:** Java's names the server's own paths. A failure names what the
  program knows (its path on the disk), and what the host threw is a fault that says only its condition,
  the exception logged. (`aFileTheHostFindsMissingIsNamedByItsPathOnTheDisk`,
  `aFaultNeverSaysTheHostsError`)
- **A shape changed is every reader's change:** when a value's shape changes, grep every reader of it,
  Lua's too. A test reads the errno itself: an exit status hides a wrong one.
  (`aLabelsErrnoComesFromItsFailuresShape`)
- **A wait is the board's to say:** only the board knows the id whose news ends a wait, so a `busy` or
  `held` a device builds itself has none, and mcos waits on it for ever. A device past the board's check
  that meets a wait is the host's bug: an `internal_error`.
  (`aCraftGivenPastTheBoardWhileOneRunsIsAnInternalError`, `aWaitItsBodySaysIsAnInternalError...`)
- **A search's view of the world goes into the server's cache:** the game's pathfinding context
  caches what each place is (`PathTypeCache`, the server's, every mob's), so a search that sees a
  chunk as nothing (not loaded, or past a region cut off at chunks) leaves holes in every mob's
  world till those places change. The walk's search reads the world itself (`GolemGround`), and a
  flight's context judges an unloaded chunk's places open without caching them.
  (`aSearchIntoAChunkNotLoadedLeavesTheServersCacheOfPlacesAlone`; the stress test's chunk-bounded
  searches run last for it)
- **A floor under something solid isn't a floor:** the highest surface its body fits on within its drop may
  be under a wall's floor, a way down through solid stone. A drop is the first floor straight under its
  feet, its body fitting where it is. (`aWayRoundFartherThanTheRangeIsBlocked`,
  `aWalkWithNoWayNearerEndsBlockedOnTheLastMiddleItReached`)
- **To pass one entity, exempt that entity, never collisions:** a landing settles through its own solid
  legs because the torso's `canCollideWith` skips just them; `setPos`, which has no collisions, would take it
  through a roof or a slab too. (`aLandingIsBlockedByABlockInItsLastBlocksAsAnywhere`)
- **A carry moves what's the frame's, never what's the world's:** a walk's line and target are its
  frame's, so a field's carry moves them; a way its search found round a wall is the world's (the wall
  hasn't moved), so it's dropped and searched again. (`heldMidWayRoundAWallAndLetGoItsWalkGoesOnToItsEnd`)
- **What a hold remembers outlasts a save:** a state a later event computes from (where a field took a
  golem, `frozenAt`) is saved with what holds it, or a golem loaded mid-hold loses the carry before the
  save. (`heldCarriedAndSavedItsOriginIsCarriedOnceLetGo`)
- **A block's state isn't the block:** leaves change state as their log goes, crops as they grow;
  what's tied to a block (a golem's breaking) compares the block, not its state.
  (`aBlockWhoseStateChangesWhileItsBrokenStillBreaks`)
- **Game tests run side by side:** a sensor in one hears and sees its neighbours' (a part put in a
  golem 13 blocks off is a sound): a sensor's test counts only what it made, by where it was.
  (`anAudioSensorHears...`)
- Mouse buttons are SDL-numbered (left 1, right 3): use the constants. SDL sends typed characters
  only while text input is on: a screen that takes typing turns it on.
- `.gitignore` patterns without a leading `/` match at any depth: anchor root-only rules.
- **Fabric's client tests use common code too:** `:common`'s compile doesn't build them. After
  changing a common method's signature, compile `:fabric:compileGametestJava` before `testAll`.
- **A gate reads the gated command's own exit:** `./gradlew testAll ...; echo "exit $?"` run in the
  background reports the echo's status, always 0. Run it with nothing after it, and read its own status.
- **A game test's `maxTicks` is a deadline it isn't about:** one booting mcos off a disk (a board call a
  read, a tier 1's the slowest) takes hundreds of ticks on a loaded host; such a test gets thousands (the
  tree job's 3000), as it waits for the state it needs anyway. (`aNewEepromBootsMcosFromATier1Disk`)
- **A file a test reads is the test task's input:** undeclared, a change to it alone leaves the tests up
  to date, never run. Declare it (`inputs.file`, as `docs/` and `.agents/FIELDS.md` are).
  (`FieldDictionaryTest`)
- `GameTestHelper.assertValueEqual` throws on a null value (it calls `value.equals`), crashing the
  test server instead of failing the test: compare with `Objects.equals` in an `assertTrue`.
- **`x or "-"` hides a false:** ask `x == nil` when false is an answer (a lossy queue's `lossless` in
  `/sys`). (`sysShowsADevicesQueues`)
- **What breaks wakes whoever waits on it, in every queue of it:** a connection's reader hears from `data`, and
  one waiting for room hears from `events` alone, so a break said in only one leaves the other waiting for
  ever. (`oneThatBreaksWithMuchUnsentEndsItsWritersWait`, `anInternetSocketResetEndsTheWriteWaitingOnIt`)
- **A host says a reset once, to whichever thread asks first:** a connection's writer told of it, its reader
  finds a clean end, so what was cut off looks whole. An end that comes while a piece is being sent is
  the other end's only if that piece goes. (`aResetTheSendingHearsAloneIsNoEnd`)
- **A test never waits on its own thread for what its ticks bring:** nothing ticks a computer but the test, so a
  blocking `accept()` before the program has connected waits for ever. Settle on a file it writes first.
  (`anInternetSocketResetEndsTheWriteWaitingOnIt`)
- **A call said to be free is counted:** a fast path that misses gives the same answers, only slower, so nothing
  but a count of calls shows it (`LuaRunner.answered`).
  (`readsOfAQueueThatNeverHadAnythingNeedNoCall`)
- **`a and f() or b` keeps one of f's answers:** a call in the middle of an expression is cut to its first
  value, so a failure's why, errno and table are lost. Write the branch out when a call answers several.
- **A log's reader meets every kind of its entries:** the internet card's log has requests, connections and
  ports, each with fields of its own; a program reading one shape fails at the first of another.
  (`theManualsWebServerAnswersEachVisitorWhileAnotherIsSlow`)
- **What a program polls for and never takes makes every poll ready:** a file's `PRI` is every queue of
  it, so a program that polls a card takes its own sets' results too, or names the queues it takes (`queues = {"events"}`), or
  they wake it for ever. (`theDoorOpensOnAPressAndClosesWhenNothingChanges`)
- **One word for two limits is a trap:** a frame too long and a full card are two limits, and only the
  second is worth another try, so each has its own `of` (`frame`, `data`).
  (`aFrameTooLongIsRefusedAndFramesWaitInOrderWhileAProgramRuns`)
- **A fixed sleep isn't another thread's progress:** on a loaded host the thread may not have got there. A
  test waits for the state it needs (`thread:status()`, `sys.threads()`: `suspended`).
  (`aCommandWaitingOnACardForItsRobotGoesAsAStopEndsTheWalk`)
- **A state that passes by itself is missed on a loaded host:** a test that looks for one (`busy` on a screen, a
  connection still connecting) may first look once it's gone. Make it last till the test ends it: a busy loop on the
  computer's ticks, a TLS connection its server never answers.
  (`theInboxIsSavedWithTheComputerAndTheDevicesKeepTheRest`, `aShutdownThatCantGoSaysWhy`)
- **A full queue isn't full for good:** the firmware takes a few items ahead as any wait ends, which frees
  room in the device, so an action given to a device just filled may go. A test that needs one held up
  has its program give actions till none goes (`GIVE`'s `stuck`); ticks with the device full don't say it,
  as on a starved host they pass while the computer runs nothing.
  (`aProgramThatNeverReadsItsOwnResultsWaitsOnItself...`)
- **A wait that's already true waits for nothing:** a computer given something to do is idle still till it
  begins, so a wait for the end of something counts what hasn't begun (the harness's `untilIdle`).
  (`idleIsAfterWhatTheServerWasGivenToDo`)
- **Without job control, a background command reads `/dev/null`** (POSIX's), or it takes what's typed at
  the shell. A half-typed line on the screen is somebody else reading the keys.
  (`aBackgroundJobNeverTakesWhatsTypedAtTheShell`)
- **A test that changes what every test shares takes its lock:** every test that reaches
  `InternetCard.policyFrom` has the `@ResourceLock` (`McosTest.INTERNET_POLICY`), and sets its internet up
  through `TestInternet`.
- **A count of what waits is true for that moment only:** a lossy queue is trimmed at its tick's end, so what
  was counted may go before it's read, and skipping by the old count skips what comes next. A queue found empty
  says nothing waits, whatever the count said. (`aFileOpenedAsABurstIsTrimmedReadsAllThatComesAfter`)
- **A burst isn't one moment to a reader:** the first item wakes the kernel, which may take one mid-burst.
  Assert what holds however it falls: what's read and what's `lost` add up to what was made. Nor do two
  items put in one after the other end a wait together: a test wanting both has its program wait for a key
  typed after them. (`aLateReaderIsToldAllItLostAndAnotherLosesNothing`,
  `anIdGivenTwiceIsOneEntryWithBothItsQueues`)
- **A loaded computer's bus isn't all there till its first tick:** its cables are looked along then, so what's worked out from the
  bus before (the console's size, who's in its group) is worked out from a part of it, and what's kept is lost. It waits for
  the program to go on (`ConsoleSplitter.resumed`). (`aConsoleOnACabledScreenKeepsItsSizeAndTextOverALoad`,
  `itsGroupAndSizeGoOnAfterALoad`)
- **Unloading isn't stopping:** "your program's gone" and "your program's saved" are two calls
  (`accepting(false)`, `suspend`): a cabled device still loaded keeps its results for a computer whose
  chunk unloads, and a computer loaded before its cables are walked isn't told they all left.
  (`aCabledPistonsResultWaitsForItsUnloadedComputer`,
  `aLoadedComputersProgramIsntToldItsCabledDevicesLeft`)
- **A device that left begins again:** its counter, what the kernel had taken of it and whoever waits on it
  are all about the device as it was. Each is put right as the bus says `left` (`k.left`), or a file open
  on it skips the returned device's items as old ones, and what waited on its full queue waits for ever.
  (`aFileReadsOnWhenItsDeviceIsBackWhatItHadFirst`, `anActionHeldUpByAFullQueueEndsAsItsDeviceGoes...`)
- **Listen only to what was just found empty:** a queue listened to with something in it, one the poll
  wasn't asked about or whose items it never takes, ends the idle wait at once, for ever.
  (`aPollThatDoesntAskForARequestsNewsRests`,
  `aPollOfAFileOpenOnlyToWriteWaitsWithoutSpinning...`)
- **Every board call the server answers ends a task's turn,** not only a device's method: the firmware
  begins a new slice at each, so a loop of them would keep the others from running. A new board call sets
  `called`. (`aLoopThatOnlyAsksTheBoardLeavesTheOthersTheirTurns`)
- **What the kernel does only when idle never happens beside a busy program:** work the kernel owes
  (hot-plug) is done each pass. (`aDevicePutInIsSeenWhileAProgramNeverWaits`)
- **What a program makes up, the server holds:** ids, queue names, a call's arguments kept in its result, a
  URL in a log are in the server's memory and its save, not the program's RAM. Anything of a program's kept
  past its call has a bound, and what it's given ahead counts against its memory before it arrives.
  (`namesAreBoundedAndMadeUpOnesArentKept`,
  `whatADeviceCantTakeIsTheProgramsErrorAndTooMuchIsRefused`, `aFloodToAProgramWhoseMemoryIsFull...`)
- **Two steps of one change are one to a save:** what a save reads together changes under one lock (an
  internet request marked logged, and its entry in the log). (`anInternetCardsLogOutlastsASave`)
- **Off the ground isn't falling:** a golem just set down isn't on the ground till the game moves it. A
  fall has nothing right under it. (the golem game tests' first commands: `BotGolem.falling`)
- **One interrupt for two reasons is nobody's:** a sound card's room after a refused write and its having
  played out are states said in an event, whoever waits for which; flags about who's waiting go wrong as
  soon as there are two. (`aWriteAfterASyncDoesntKeepItFromSayingItRanOut`, `aWriteAndASyncWaitAtRest`)
- **A device that a program waits on saves what ends the wait,** or the program waits for ever after a
  load. (`aProgramWaitingForASoundCardsRoomPlaysOnAfterALoad`) And what a card saves isn't the players': it's
  never sent to them. (`whatAHubsSoundCardHoldsIsSavedAndNotSentToPlayers`)
- **What's kept is kept for somebody:** anything kept past its owner says who that is, and who finds it
  compares (a device's queues, kept for its own computer's program: `LastBus`).
  (`aDeviceKeepsWhatItHoldsForItsOwnComputerAndStartsOverOnAnothers`,
  `aPistonTakenByAnotherComputerStartsOver`)
- **A reset forgets what's under way, not only what's waiting:** a piston's move under way would end in the
  next program's queue. (`aMoveUnderWayAsItsProgramEndsIsNoResultOfTheNexts`)
- **"The battery" is every bay:** a slot constant is a range's start: loop over its bays.
  (`aGolemsBatteriesChargeInSeriesFromTheFirstBay`)
- An empty dedicated server stops ticking after a minute unless `pause-when-empty-seconds=-1`
  (`scripts/devserver.sh` sets it).
