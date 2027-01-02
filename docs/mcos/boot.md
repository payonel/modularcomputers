---
title: Boot
section: mcos
order: 10
---

What happens between pressing the power button and seeing a prompt.

## 1. The CPU runs the EEPROM

A [CPU](/hardware/cpu/) only runs what the [EEPROM](/hardware/eeprom/) holds. The EEPROM is a fixed
slot of the board, like the reset vector of a real chip. If the EEPROM has nothing the CPU can run,
the computer [aborts](/hardware/cpu/#aborts): it turns off, its power light blinking amber.

A new EEPROM comes with [a boot manager](/hardware/boot-manager/), as a UEFI board has. It boots the disk its boot
entries name, or with none, the first disk on the [bus](/concepts/bus/) that has `/init.lua`.

So with no boot entries, the order of the bus decides: a computer with several disks boots the first
one that has `/init.lua`. To boot another, make it an entry with
[`efibootmgr`](/programs/efibootmgr/):

```sh
efibootmgr -c -d storage1 -L backup   # entry Boot0000: the second disk, first in BootOrder
efibootmgr -C -d storage1 -L test     # or: an entry left out of BootOrder (Boot0001)...
efibootmgr -n 1                       # ...booted next time only (1: the entry, not the disk)
efibootmgr -v                         # what's set, and which disks are on the bus
```

## 2. The kernel starts

`/init.lua` is the kernel. It is told its boot disk's address and its [command line](#the-command-line).

The kernel:

1. loads its own parts from `/lib/modules/` on the boot disk,
2. mounts the boot disk on `/`, the device files on `/dev`, what the devices are on `/sys` and
   a filesystem in memory on `/tmp`,
3. clears the screen and prints `mcos` and its version,
4. mounts every other disk on the bus (see [Filesystem](/mcos/filesystem/)).

### The command line

The [options of the boot entry](/hardware/boot-manager/#what-your-operating-system-is-given) that booted it, as a Linux kernel's. The
EEPROM passes them on; these words are mcos's:

| Word | What it says | Without it |
|---|---|---|
| `log_entries=<n>` | how many entries the kernel's log keeps; each takes some memory | `200` |
| `init=<path>` | the program to start on the console | `/bin/sh` |
| `rc=<path>` | the script to run first | `/etc/rc` |
| `console=<address>` | the device its console is on | `console`, the board's: every screen |

[`efibootmgr`](/programs/efibootmgr/) gives an entry its options, as on Linux:

```sh
efibootmgr -c -d storage0 -L mcos -u log_entries=1000
reboot
dmesg                                 # says it: command line: log_entries=1000
```

With no boot entry (a computer's first disk, found by looking), there are none. To try some first, leave the entry out of the
order and boot it once: `-C` in place of `-c`, then `efibootmgr -n` with its number.

## 3. /etc/rc

The kernel runs `/etc/rc` with `sh` on the console, to its end. This is the boot script, as BSD's
`/etc/rc` is. By default it:

1. mounts a filesystem in memory on `/run`,
2. sets the host's name from `/etc/hostname`, if there is one,
3. runs `rc boot`, which starts every service enabled in `/etc/rc.conf`.

See [Services](/mcos/services/).

## 4. The shell

When `/etc/rc` is done, the kernel starts `/bin/sh -l` on the console, a login shell. It runs
`/etc/profile`, goes to `$HOME` (`/home`) and runs `$HOME/.shrc` if there is one, then shows the
prompt: see [The shell](/mcos/shell/).

The kernel is init: when the shell ends (you pressed Ctrl+D on an empty line), the kernel starts it
again, as init respawns a getty. If it can't start it (the file is missing or broken), it says why
on the console and tries again after five seconds.

## Stopping

[`poweroff`](/programs/poweroff/) (and [`halt`](/programs/halt/), the same) and
[`reboot`](/programs/reboot/) end every process first, closing their files so the disks get what
was written, and then turn the computer off, or restart it. These are the clean ways out; anything
else is an [abort](/hardware/cpu/#aborts). At boot, mcos logs why the last run ended when it was
an abort (`dmesg`), and `/sys/firmware/last_shutdown/` has it (`cause`, `message`, `time`).

## Watching a boot

`dmesg` shows the kernel's log: the devices that joined the bus, mounts, and the kernel's own
messages. See [dmesg](/programs/dmesg/). What a device reports isn't there:
[`evtest`](/programs/evtest/) shows it (`evtest motion0`).

## The computer after a save

A saved, running computer does not boot again when its chunk loads: it goes on where it was. See
[Persistence](/concepts/persistence/).
