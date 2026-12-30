# Open issues

Every open item lives here, and only here: known bugs, gaps, decisions waiting for the user, and
unknowns to check or measure. Other docs say what is (`AGENTS.md`, the manual) or what's planned to
be built (`.agents/PLAN.md`); none of them notes an open item. A newly found one is added here. The
commit that resolves an item removes it; resolved items aren't kept (git has the history).

## Bugs

- **A process's finalizers run in other processes, and in the kernel.** Everything the EEPROM runs
  is one budget group to LungoLua, so a `__gc` a process set runs on whichever coroutine reaches the
  next instruction boundary. One that loops there (probed, 2026-12-29): on another process's coroutine,
  that process is stuck till it's killed (killing the one that set it changes nothing), and the rest
  run on, as the timer still stops it; on the kernel's (its own collection before a spawn, past half
  the RAM, for one), no process runs again and ^C does nothing, as the scheduler is under it: only the
  power button ends it. A save works in both, and the loaded computer is stuck as it was. On
  Linux a process's finalizers run in it, or not at all. Any kernel on the machine has the same. Open:
  a group a process (the engine keeps a queue a group; the firmware would have to offer it), or mcos
  giving its processes no `__gc`.
- **A process's Lua can still reach the kernel's coroutine.** Read from the code, not probed: a syscall
  is served on the kernel's coroutine with the arguments as given, so one that calls a method of an
  argument or walks it with `pairs` runs the process's metamethods there (`open`'s `mode:gsub`,
  `poll`'s `pairs(fds)`), and `getmetatable("")` is the one string metatable, the kernel's too, so a
  process can replace `__index` for it. One that loops would hang mcos. Recommended: arguments copied
  raw at the syscall's door (`fromuser`), and `getmetatable` giving a process no string metatable.

## Gaps

- **A device's own fault through an ioctl is `EINVAL`.** devfs's ioctl (`devfs.lua`, the
  `return nil, why, "EINVAL", failure` after the `limit` check, ~line 860) gives every refusal
  `EINVAL`; Linux reports a device's own failure (`fault`: `io_error`, `internal_error`, `missing`)
  as `EIO`. Recommended: `fault` → `EIO`.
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
- **The operator card's and the internet card's logs aren't saved.** `Device.saved` says a save
  isn't a power cut (events waiting for a program are kept), and every other device with an
  `EventQueue` keeps its events through a save; these two logs don't (the operator card's says
  "Not saved.", its `onChange` a no-op, so an entry doesn't mark its chunk changed either), so a
  command's or a request's entry not yet read is gone after an unload. Whether that's meant (an
  internet card's requests can't outlive a save, so its log might go with them) is the user's call.

- **A Disk Station's action refused after it's paid.** `DiskStation.onTarget` pays before the action is
  checked, so a clone refused as too large, or an update refused on a raw disk, spends its power for
  nothing. Recommended: check first, then pay.
- **An idle energy field's `get` leaves fields out.** It answers `{state = "idle"}` alone, against
  "every field always there" (AGENTS.md): `name`, `forward`, `right` and `up` are missing. Open: their
  none (`name = ""` and 0s, as `drift`'s, though 0s read as a place).

- **A charging pad charges only a golem's first battery.** `ChargingPadBlockEntity.charge` fills the one
  in the first bay (`UPS_SLOT`), so a tier 2 golem's second never charges on a pad.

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

None known.
