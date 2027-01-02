---
title: The EEPROM's boot manager
section: Hardware
order: 71
---

The program a new [EEPROM](/hardware/eeprom/) comes with. It finds an operating system on a disk and starts it:
[mcos](/mcos/), or one [of your own](/os/).

## What it does

At power-on, as a PC's UEFI firmware:

1. **`BootNext`:** the boot entry set for this time only, if there is one. It's cleared first, so the next power-on
   is back to normal.
2. **`BootOrder`:** each boot entry listed there, in turn.
3. **Looking:** with none of those to boot, the first disk in [bus order](/concepts/bus/) that has `/init.lua`.

An entry whose disk isn't on the bus, or doesn't have its file, is skipped. So is a file that isn't valid Lua, after a line on
the screen saying why (`boot: sata:1: init.lua:7: ...`).

With nothing left it says `boot: no bootable disk: press a key to try again`. A key, or a device joining the bus, restarts
the computer to look again.

With no entries set, a computer with one disk just boots it. Entries are for choosing between disks, and for giving an
operating system options.

## Boot entries

The chip keeps up to eight, `Boot0000` to `Boot0007`, in its [NVRAM](/devices/eeprom/#nvram-the-boot-entries):

| | What it is | Without it |
|---|---|---|
| Disk | the disk, by its id | an entry needs one |
| File | the file on it to run | `/init.lua` |
| Label | a name for you to read | none |
| Options | what the file is given as it starts | none |

In mcos, [`efibootmgr`](/programs/efibootmgr/) sets them:

```sh
efibootmgr -c -d storage1 -L "my OS" -u quiet color=green   # a new entry, first in BootOrder
efibootmgr -v                                               # what's set
```

Any program can, with the EEPROM's [methods](/devices/eeprom/#setbootentrynumber-disk-path-label-options--nothing), so an
operating system of your own needs no mcos for it:

```lua
local disks = {}
for _, device in ipairs(board.list()) do
  if device.type == "storage" then disks[#disks + 1] = device.id end
end
board.invoke("eeprom", "setBootEntry", 0, disks[1], "/init.lua", "my OS", "quiet color=green")
board.invoke("eeprom", "setBootOrder", {0})
```

## What your operating system is given

The boot manager runs the file as a function, with two values:

```lua
local disk, options = ...
```

- **`disk`:** the address of the disk it came from (`sata:1`), to read its other files from.
- **`options`:** the entry's options, one string, as they were set. An entry with none gives `""`, and a disk found by looking
  gives `nil`.

The boot manager never reads the options: what they mean is up to the operating system, as a Linux kernel's command line is the
kernel's. mcos takes [`log_entries=`, `init=` and others](/mcos/boot/#the-command-line). Yours can take what it likes:

```lua
local disk, options = ...
local set = {}
for word in (options or ""):gmatch("%S+") do
  local name, value = word:match("^([^=]+)=(.*)$")
  set[name or word] = value or true
end
if not set.quiet then
  board.invoke("console", "write", "my OS, from " .. disk .. "\r\n")
end
```

The file mustn't return: a program that leaves the EEPROM [aborts](/hardware/cpu/#aborts) the computer. It ends with
`board.poweroff()` or `board.reboot()`.

`getBoot().current` says which entry booted the computer, `-1` when its disk was found by looking.

## Your own in its place

The boot manager is an ordinary Lua program on the chip. In mcos, `cat /dev/eeprom` shows it, and
[flashing](/devices/eeprom/#flash-a-new-image-safely) another image replaces it. The NVRAM stays, so a boot program of your own can use
the same entries, or ignore them. A newly crafted EEPROM has the boot manager again.
