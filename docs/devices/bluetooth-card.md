---
title: Bluetooth Card
section: Devices
order: 80
---

A Bluetooth card in a computer links that computer's bus to another block's board, with no cable. A
program reads and sets the link the card holds, as a player does by right-clicking a block with it.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `bluetooth` |
| Address | An expansion slot path such as `exp:0` |
| Interrupt | None |
| Info | `kind` (`bluetooth`) |

</div>

## Boards and links

A link names a **board**, not a card: the id of a computer, a hub or a screen, as a UUID. A card's
**board** is the one its own computer is: what another card links to, to reach it. The link lives on
the card's item, read and written there. The board need not be present when you link to it.

A link works as a cable between the two blocks does, at any distance in the same dimension, and uses
no power. Both blocks need a Bluetooth card in them, and both must be loaded. What a cable carries
crosses it: devices join the bus, and wired [network cards](/devices/network-card/) hear each other.

See [Bus](/concepts/bus/) for how linked blocks join a computer's bus.

## In mcos

With the [devices library](/mcos/devices-library/):

```lua
local devices = require("devices")
local card = assert(devices.open("bluetooth0"))
card.setLink("5f0c0000-0000-0000-0000-000000000000")
print(card.getLink(), card.getBoard())
```

From the shell, its `link` and `board` are files in [`/sys`](/mcos/dev/#sys-the-devices-as-text), `-` for none, and `link` is set
by writing it:

```sh
cat /sys/class/bluetooth/bluetooth0/link
echo 5f0c0000-0000-0000-0000-000000000000 > /sys/class/bluetooth/bluetooth0/link
echo - > /sys/class/bluetooth/bluetooth0/link
```

The card has no queues, so there's nothing to wait for. Its methods are `/dev/bluetooth0`'s
[ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

It gives nothing by itself, so there's nothing to watch: it has no [queues](/concepts/queues/), and
[`evtest`](/programs/evtest/) says so and ends, with exit status 1:

```
$ evtest bluetooth0
evtest: /dev/bluetooth0: a device with no queues, which gives nothing to watch
```

`cat /sys/class/bluetooth/bluetooth0/link` says what it's linked to now.

## Methods

### getLink() → id or nil

The id of the board it links to, or nil.

### setLink(id) → nothing

Links it to the board with that id, as linking it by hand does. Nil, or no argument, links it to
none. The board need not be there now. An id that is not a UUID, or not a string, fails with
`bad_argument` (`expected = "board_id"`). Through the ioctl it answers `true`.

### getBoard() → id or nil

The id of the board it is in: its computer's, what another card links to, to reach it. Nil if it
has none.

## Events

None.

## Examples

Run these with `lua name.lua`, from a computer with a Bluetooth card.

### Link from a shell

```sh
cd /sys/class/bluetooth/bluetooth0
echo 5f0c0000-0000-0000-0000-000000000000 > link
cat link
```

Replace the id with a real one: `cat /sys/class/bluetooth/bluetooth0/board` on the other computer says its.

### Switch between boards

```lua
{% include bluetooth-switch.lua %}
```
[Download bluetooth-switch.lua](/examples/bluetooth-switch.lua)

An [alias](/mcos/shell/) makes it one word: `alias next='lua /home/bluetooth-switch.lua 5f0c... 9a21...'`.

### Remember a link

```lua
{% include bluetooth-remember.lua %}
```
[Download bluetooth-remember.lua](/examples/bluetooth-remember.lua)
