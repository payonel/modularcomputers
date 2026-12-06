# Open issues

Every open item lives here, and only here: known bugs, gaps, decisions waiting for the user, and
unknowns to check or measure. Other docs say what is (`AGENTS.md`, the manual) or what's planned to
be built (`.agents/PLAN.md`); none of them notes an open item. A newly found one is added here. The
commit that resolves an item removes it; resolved items aren't kept (git has the history).

## Bugs

- **Wake-on-LAN takes frames and drops them.** A powered-off network card with a wake message
  answers "taken" to every frame (`NetworkCard.hear` returns null), but only a frame holding the
  message does anything (it presses the power button); the rest go nowhere, against "a card never
  drops a frame", and a TCP sender to it waits for ever. Recommended: refuse a frame without the
  message as `unreachable`, so a connection to it ends `EHOSTUNREACH`.
- **A process's unended last line to a busy device is lost when it exits.** `sys.close` waits for
  it (devfs's `flush`, `aClosesLastLineWaitsForABusyRobotAndGoes`), but `exit` (init.lua) releases
  the descriptor straight to `vfs.close`, whose devfs `close` gets `k.BLOCK` from `set` and drops it.
- **A save test fails now and then under `testAll`'s load.**
  `LuaRunnerTest.aSaveCarriesOutNoCallsSoTheDevicesAndTheProgramAgree`: "the save made no call",
  the counter at 1. It passes alone and with its class. Nothing in it serves the server queue, so
  something made a call (answered off the server thread? `queuedCalls` counting another call?). Make
  that state on purpose in a test, then fix: a save that moves data would be a real bug.
- **A wait on every source reports the console and its terminal raised with nothing to read.**
  `board.waitForInterrupt(0.1)` with no sources, right after `board.invoke("console", "read")` took a
  line, answers `{"console", "id:screen"}`, and a read of either gives nil, again at the next wait.
  Likely a stale report (the published status, or `take` filling the inbox for the terminal behind
  the console). Reproduce with a `LuaRunner` unit test (a console over one terminal), then fix.

## Gaps

- **The inbox page's C# link goes to LungoLua's repository, not the example.** `docs/os/inbox.md`'s
  "The same in C#" links to `github.com/payonel/lua/tree/lungolua`; the lua thread is moving the
  example there (2026-12-05) and will say its path. Then link to it.
- **A device's own fault through an ioctl is `EINVAL`.** devfs's ioctl (`devfs.lua`, the
  `return nil, why, "EINVAL", failure` after the `limit` check, ~line 860) gives every refusal
  `EINVAL`; Linux reports a device's own failure (`fault`: `io_error`, `internal_error`, `missing`)
  as `EIO`. Recommended: `fault` → `EIO`.
- **Tier 3 battery bays: 3 in code, 4 in the manual.** `CaseTier.TIER_3` and `CaseMenu.UPS_BAYS`
  are 3; `docs/hardware/case.md` (Battery bays row) and `docs/hardware/battery.md` say 4.
- **Boot entry paths are ASCII only.** `BootVariables`: 8 entries, paths of at most 128 characters,
  printable ASCII with no spaces (`pathInvalid`). The user wants UTF-8 everywhere, and labels already
  take any code point.
- **The cable walk stops silently at 4096 blocks.** `CableWalk.MAX_CABLES` ends the walk with no
  log or event, and `docs/hardware/cable.md` doesn't say it.
- **Labels count UTF-16 units.** `Label.MAX = 32` is checked with `label.length()`, not code points;
  `Label.invalid` has two stacked javadoc comments.
- **A shove that only turns the robot says no heading.** Off its spot by heading alone
  (`BotGolem.offPlan`'s `turned`), its `drift` is `{forward = 0, right = 0, up = 0}`: `drift` has
  no heading, so a `shove` notice or a `drifted` end can't say what moved.
- **Devices that don't report every change to their state.** Against the rule (`AGENTS.md`: "A
  device reports every change to its state"): the robotic piston (its arms), the photomask (its
  work), the screen (what it shows; its keys come as data), a case's battery (its charge). Each
  needs events of its own.
- **A full key queue drops a key silently.** `Terminal.INPUT_CAPACITY` (256): past it a key is
  dropped, as a PC's keyboard buffer drops it, but a PC beeps, and terminals have a bell now
  (`TerminalBell`). Recommended: ring it on a dropped key.
- **The Disk Station doesn't save its disks' change reports.** A case saves its disks' reports with
  the computer (`BoardAssembly`, `DeviceSave`); `DiskStationBlockEntity` doesn't, so they're lost at
  an unload.
- **Signal handlers run only on the way back from a syscall.** A process busy in Lua sees its signal
  at its next syscall (init.lua's signal delivery); Linux runs handlers on any return to user mode.
- **Nothing starts the shipped NeoForge jar or a NeoForge client.** The tests run NeoForge from its
  dev folders, server only (`.agents/TESTING.md`); a NeoForge release jar or client that doesn't
  start goes unnoticed.
- **`.agents/OC-DEVICES.md` is out of date.** Written against master of 2026-10-26: it still names
  `pose`, `hover`, `arrived`, `broke`, a `swing` answering `"breaking"`, and other shapes since
  replaced. Redo it against today's devices.

## Decisions for the user

- **The rename to "Unyielding Computers".** Syscalls freeze, they don't yield. It touches the mod id,
  the package, `maven_group`, the archives name, both loaders' metadata, the mixin configs, the
  config file's name, the world's `modularcomputers/disks` folder, the GitHub repo and the Pages URL:
  about 4,300 occurrences in 640 files, and the paths of about 880. No save compatibility is needed
  and nothing is published. Open: whether to rename, and the new mod id.
- **0 as no limit for the internet card's settings.** Its timeouts and request counts take "more
  than 0" (`InternetLimits`, `docs/settings.md`). curl's `--max-time 0` and wget's `--timeout=0`
  mean no limit. Recommended: yes, the defaults staying finite; `internet.request_timeout` is what
  bounds a request's server thread.
- **The internet card: raw TCP, and rate limits.** OC's `connect` (raw TCP to the internet), if
  wanted; rate limits a card or a player, if servers need them.
- **Bluetooth's reach and cost.** A link reaches any distance within a dimension (`Bluetooth`'s
  registry is a level's), for no power, and wired frames cross it at the wired send cost
  (`NetworkCard`: `wiredSend`), undercutting WLAN's cost a block. None of it is in
  `docs/devices/bluetooth-card.md`. Open: a range limit or a cost, and whether links show
  differently in the bus order.
- **Fair order for threads waiting on one device.** devfs's `command` asks a busy device again for
  each waiting thread; whichever asks first after its end gets it, so no thread is promised its turn.
  Open: whether waiters take turns in order (a FIFO a device in devfs).
- **A look while held in a field.** A held golem's robotics is frozen: `scan` and the other
  commands answering at once are refused `held`, so it's blind (the tree job feels its way with the
  field's moves). Open: whether `scan` is allowed in stasis.
- **An EEPROM's size.** No limit (`Eeprom`, the user's, 2026-10-12), chosen while the whole OS lived
  on it; it now holds only a boot manager. Open: whether to give it one.
- **The power unit's name.** Watts and watt-hours (`PowerUnits`: one place, so a rename is one
  change); the user said "watts for now, maybe not for good".
- **A log's window loses lines in a burst.** A device log (`EventQueue.window`: the network card's
  traffic, the internet card's requests) drops its oldest line past its depth, however fast its
  program reads, as it reads only at its board calls' pace. The user's idea, if it matters: no bound
  within a tick; at the server tick, once the program had its chance, drop the oldest back under it.
- **Batteries.** Charging by crafting wastes what a nearly full battery can't take; whether to
  refuse the overcharge. A range or rate setting for the self-charging tier.
- **Disks in expansion hubs.** Whether a hub takes disks.
- **The Disk Station.** Whether other programs ever install from it (copied in, not formatted) or
  everything ships in mcos; whether it has tiers.
- **The console.** A log ring in it (each reader its own position, a "messages dropped" line instead
  of silent loss, as printk's); a stored preference for which displays it uses (an NVRAM variable, as
  UEFI's `ConOut`). Today it's every display, at the smallest one's size.
- **Gaps in the bus walk.** Disconnected and absent devices are left out; whether the firmware
  should see them, as PCI addresses skip empty slots.
- **The sound card's phase 1.** A volume of its own; the bandwidth of many cards near many players
  (44.1 kHz 16-bit stereo is 176 KB/s a card), maybe a setting.
- **The GPS card's shape** (PLAN.md). Its axes (forward north, -z; right east, +x; up y, so a
  program passes its fix as `-z, x, y`); its heading (a fix has none, as a real GPS's: move a block
  and fix again); its precision (whole blocks, a block's middle), range or satellites.
- **The handheld scanner's shape** (PLAN.md). How it reaches the bus (a Bluetooth-style link, a
  range); what it scans and reports, and relative to what (the computer knows no world position);
  its power (a battery); whether the computer can answer on it (a line on its display, a beep).
- **The field card's moves on block middles.** They're exact offsets; whether they should end on
  block middles, as a robot's moves do.
- **RAM sizes.** The tiers' sizes (and their ring sizes), once the VM and mcos are finished, with
  OC's values as a reference.
- **OC's methods with no answer yet.** From `.agents/OC-DEVICES.md`: whether the motion sensor
  leaves out line of sight and invisibility on purpose; whether robots or drones get a piston
  upgrade; whether robotics gets OC's `name()`; whether a swing puts out fire; whether `held()` and
  `list()` give a stack's maximum (OC's `space`); whether `scan` covers OC's `getInventoryName`.

## Unknowns

- **Host I/O on the server thread.** A file's close and the Disk Station's jobs write up to 16 MB
  on the server thread. Measure whether it stalls a tick; if it does, do the I/O off the thread
  while the program waits.
- **A golem held at a save, and its origin.** `BotGolem.frozenAt` (where a field took it) isn't
  saved, so after a load it's taken afresh: the carry before the save may not move its origin.
  Check with a game test (held, carried, saved, loaded, let go; `position` as before).
- **Two fixes with no test of their own.** A pathfinding walk paused in a field finds its way again
  once let go (`BotGolem.stasis` carries its stride); a robot's `stop` ends the threads waiting on
  its crafting card (devfs's `request.stops`, by the card's blocker).
