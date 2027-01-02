---
title: Battery
section: Hardware
order: 90
---

A battery powers a computer.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Kind | Item |
| Tiers | 1, 2 and 3 |
| Stack | 64, of identical charge |
| Slot | A battery bay in the case |

</div>

## Use

Put a battery in a battery bay of a [case](/hardware/case/): tier 1 has one bay, tier 2 two, and
tier 3 three. A computer is ready to run when it has a [CPU](/hardware/cpu/) and a battery with
charge. The case view shows the charge, the load, and how long the batteries will last.

With more than one, a computer runs on them one after another, from the last bay to the first, so the
first bay's is the last to run down. A [charging pad](/hardware/charging-pad/) charges a golem's from the
first bay to the last.

A battery is rated in days of a running computer: a tier 1 [CPU](/hardware/cpu/) running and a
[screen](/hardware/screen/), 110 W, the [yardstick](/concepts/power/#units). It holds a fixed amount
of power, so a computer that draws more (a higher tier, more devices) runs it down sooner. How many
days each tier lasts full is a server setting (see [Settings](/settings/#power-battery)), as is how
fast a tier 2 recharges itself.

| | Tier 1 | Tier 2 | Tier 3 |
|---|---|---|---|
| Recharges itself | no | yes, while it is not in use | no |

A new battery is empty. Charging and power are shown in watt-hours; see [Power](/concepts/power/).

A program can read a battery's charge, and [wait for it to change](/concepts/power/#what-a-program-sees).

## Crafting

- **Tier 1:** a row of three copper ingots, then iron, redstone, iron, then iron, redstone, iron.
- **Tier 2:** a tier 1 battery in the middle (it keeps its charge), a row of three gold ingots above
  it, iron ingots left and right of it, and below it a sea lantern, a blaze rod and a sea lantern.
- **Tier 3:** a tier 2 battery in the middle (it keeps its charge), diamonds in the top corners with a
  nether star between them, netherite ingots left and right of the middle and in the bottom
  corners, and an eye of ender below the middle.

## Charging

Put a battery and a glowing item in the crafting grid, in any arrangement. Each item adds a share of
a full tier 1 battery (a tier 2 holds twice as much, so the same item fills half as much of it):

| Item | Adds |
|---|---|
| Sea lantern | 100% |
| Glowstone | 25% |
| Shroomlight | 25% |
| Glow ink sac | 10% |
| Glow lichen | 5% |

Charge past full is lost, but an item is never used up for nothing: if the battery would be full without one of
them, the grid makes nothing. A nearly full battery takes one glowstone, not two. A full battery takes none, and
a tier 3 never needs charging.
