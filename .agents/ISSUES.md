# Open issues

Every open item lives here, and only here: known bugs, gaps, decisions waiting for the user, and
unknowns to check or measure. Other docs say what is (`AGENTS.md`, the manual) or what's planned to
be built (`.agents/PLAN.md`); none of them notes an open item. A newly found one is added here. The
commit that resolves an item removes it; resolved items aren't kept (git has the history).

## Bugs

- **A robot's swing at a block doesn't hit it as a player's does.** A player's first hit calls the block's
  own `attack` (the game's `ServerPlayerGameMode.handleBlockBreakAction`, with the held item's
  `onHitBlock` enchantments): a note block plays, a dragon egg jumps away, redstone ore lights.
  `GolemHands.swing` goes straight to breaking, so a robot mines a dragon egg into its hand.

## Gaps

- **Devices that don't report every change to their state.** Against the rule (`AGENTS.md`: "A
  device reports every change to its state"): the photomask (its work), the screen (what it shows; its
  keys come as data), a case's battery (its charge), the GPS card (its
  place, as its robot moves or a block turns). Each needs events of its own.

## Decisions for the user

- **The rename to "Unyielding Computers".** Syscalls freeze, they don't yield. It touches the mod id,
  the package, `maven_group`, the archives name, both loaders' metadata, the mixin configs, the
  config file's name, the world's `modularcomputers/disks` folder, the GitHub repo and the Pages URL:
  about 4,300 occurrences in 640 files, and the paths of about 880. No save compatibility is needed
  and nothing is published. Open: whether to rename, and the new mod id.
- **An EEPROM's size.** No limit (`Eeprom`, the user's, 2026-10-12), chosen while the whole OS lived
  on it; it now holds only a boot manager. Open: whether to give it one.
- **The power unit's name.** Watts and watt-hours (`PowerUnits`: one place, so a rename is one
  change); the user said "watts for now, maybe not for good".
- **The sound card's bandwidth.** Many cards near many players
  (44.1 kHz 16-bit stereo is 176 KB/s a card), maybe a setting.
- **The handheld scanner's shape** (PLAN.md). How it reaches the bus (a Bluetooth-style link, a
  range); what it scans and reports, and relative to what (the computer knows no world position);
  its power (a battery); whether the computer can answer on it (a line on its display, a beep).
- **RAM sizes.** The tiers' sizes (and their ring sizes), once the VM and mcos are finished, with
  OC's values as a reference.
- **OC's methods with no answer yet.** From `.agents/OC-DEVICES.md`: whether robots or drones get a piston
  upgrade; whether robotics gets OC's `name()`; whether `scan` covers OC's `getInventoryName`.

## Unknowns

None known.
