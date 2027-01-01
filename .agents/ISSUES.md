# Open issues

Every open item lives here, and only here: known bugs, gaps, decisions waiting for the user, and
unknowns to check or measure. Other docs say what is (`AGENTS.md`, the manual) or what's planned to
be built (`.agents/PLAN.md`); none of them notes an open item. A newly found one is added here. The
commit that resolves an item removes it; resolved items aren't kept (git has the history).

## Bugs

None known.

## Gaps

- **Devices that don't report every change to their state.** Against the rule (`AGENTS.md`: "A
  device reports every change to its state"): the photomask (its work), the screen (what it shows; its
  keys come as data), a case's battery (its charge). Each needs events of its own.

## Decisions for the user

- **The rename to "Unyielding Computers".** Syscalls freeze, they don't yield. It touches the mod id,
  the package, `maven_group`, the archives name, both loaders' metadata, the mixin configs, the
  config file's name, the world's `modularcomputers/disks` folder, the GitHub repo and the Pages URL:
  about 4,300 occurrences in 640 files, and the paths of about 880. No save compatibility is needed
  and nothing is published. Open: whether to rename, and the new mod id.
- **Internet sockets that listen, and datagrams** (the user's: add `bind` and `listen`, a setting, off by
  default). Open: which ports, who may connect, TLS, what a listening socket costs; `shutdown` with them;
  UDP's shape on the card, its setting and its limits.
- **mcos's system calls, made Linux's** (the user's, 2027-01-01). Decided: only drivers touch the board, which
  never waits; bytes go through `sys.read` and `sys.write`, a device's commands through `sys.ioctl`; whether a
  call waits is its file's setting, `O_NONBLOCK`, and waiting is the default; libraries are convenience; sockets
  work as Linux's. Open: which ioctls wait (an action given to a busy device, a queue's next item, `sync`), and
  what each fails with when it mustn't; the name of the ioctl that takes an item; what of `init.lua`, `sysfs`
  and `tmpfs` calling the board is the processor's (traps, the clock, interrupts) and not a device's. Decided too: `/dev` is
  Linux's, every device's file opening (its ioctls need a descriptor) and `sys.read` and `sys.write` each working
  only where the device has bytes (a terminal, a raw disk, the EEPROM, a sound card, internet requests and
  connections), `EINVAL` elsewhere; a device's state as text is in `/sys`, a small file a value. A line
  written to a `/dev` file as a method's call (`echo "walk 3"`, the user's, 2026-11-18) stays only if it fits that
  (the user's), and it doesn't: a robot has no bytes, and its actions are ioctls. A setting's file in
  `/sys` takes writes, one that can't be set is read only, and there's no program for giving devices commands: a
  program does, by ioctl or `devices`. `/sys` is
  for convenience and needn't do all a device's API does (the user's). Proposed: a line written to
  `/sys/class/<type>/<name>/methods/<method>` calls it with the line's words, as SCSI's `scan` takes its
  arguments; a method that wants a table refuses them (`EINVAL`), its file still saying what it does. The manual and the code say what an ioctl does
  today, and change together. The code
  today: a socket has no read, write or accept that doesn't wait: Linux's are
  `O_NONBLOCK` and `MSG_DONTWAIT`, failing with `EAGAIN` (`EWOULDBLOCK`, the same number). Polling for 0
  seconds stands in for a read's, not for a write's: `OUT` says there's some room, and `sys.write` waits till
  all of it is taken. `read`, `write` and `accept` are system calls on Linux, never ioctls. A device's
  methods as ioctls are Linux's way; a device file's `read` and `listen` ioctls have one precedent (V4L2's
  `VIDIOC_DQEVENT` and `VIDIOC_SUBSCRIBE_EVENT`, polled by `POLLPRI`), where evdev gives its events by
  `read(2)`; an internet request's and connection's bytes by ioctl, `read(2)` and `write(2)` failing with
  `EINVAL` on them, have none. The manual's `sys.poll` doesn't say that `IN` is always true of a file with a
  state to read, so that `IN` with `PRI` there never waits.
- **An EEPROM's size.** No limit (`Eeprom`, the user's, 2026-10-12), chosen while the whole OS lived
  on it; it now holds only a boot manager. Open: whether to give it one.
- **The power unit's name.** Watts and watt-hours (`PowerUnits`: one place, so a rename is one
  change); the user said "watts for now, maybe not for good".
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
