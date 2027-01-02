---
title: Network Card
section: Devices
order: 60
---

A network card sends frames over the cables to another card's address, or to every card it reaches.
It has the shape of a real NIC.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `network` |
| Address | An expansion slot path such as `exp:0` |
| Queues | `data` (frames that came; lossless), `events` (its traffic, a log; lossy) |
| Wake | A frame can turn its computer on ([Wake-on-LAN](#frames-that-come)) |
| Power | A little at rest (a server setting: see [Settings](/settings/#power-draw)); each send costs power (a server setting: see [Settings](/settings/#power-cost)) |
| Frame size | At most 8192 bytes |
| Info | `kind` (`network`), `wireless` (false) |

</div>

The wireless cards, which send through the air, are on [WLAN Cards](/devices/wlan-card/); both kinds
have the same methods. A wired card hears only wired cards, and a WLAN card only WLAN cards.
Nothing routes between the two networks.

## Addresses

A card's address is its id (a MAC address burned into the card: its item's serial number), without
the `id:` prefix. `send` takes it with or without the prefix. A frame goes to the card with that
address, or to all cards in reach (a broadcast).

A wired frame reaches the cards the cables reach from the card's block, through hubs and screens
and across Bluetooth links, ending at a computer. A cable is a shared fabric: two cases on one
cable are two hosts on it. Two cards in one block are on the same wire, 0 meters apart.

## Nothing is dropped

A frame sent to one card is taken, or the sender hears why not at once. The card never tries again;
that is software's job (mcos's TCP does).

- `{why = "limit", of = "data", max}`: the other card's `data` [queue](/concepts/queues/) is full (`max`
  its capacity), or no program on its computer is taking data. Worth trying again.
- `{why = "network", reason = "unreachable", message = "no card in reach"}`: no card at that address in reach, or it
  is off.

A broadcast is best effort: it says how many cards took it.

## In mcos

mcos sends and receives through sockets (UDP and TCP), with Linux's names for interfaces (`eth0`,
`wlan0`). Ports belong to the kernel, in the frame's data: the card knows only addresses. See
[Networking](/mcos/networking/). A card's address is shown by [`lsdev -i`](/programs/lsdev/).

The card itself is `network0` (`network1` for the next card, wired or not), for its settings and its traffic. With the
[devices library](/mcos/devices-library/):

```lua
local devices = require("devices")
local card = assert(devices.open("network0"))
print(card.address())        -- this card's address
card.setWake("letmein")
local frame = card.event()   -- waits for the next frame in or out: an entry of its traffic log
print(frame.event, frame.bytes, frame.ok)
```

From the shell, [`/sys`](/mcos/dev/#sys-the-devices-as-text) has its `address` and its `wake` message (`-`: none), which is set by writing
it:

```sh
echo letmein > /sys/class/network/network0/wake
```

The frames themselves are the kernel's, for its sockets: the card's `data` queue isn't offered through
its file. Receive through sockets; sending by `send` and `broadcast` works alongside them.

Its methods are `/dev/network0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints each frame the card sends or gets, and how it went, until Ctrl+C:

```
$ evtest network0
Device: network0, type network, id:7e3d1f00-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=arrived address=5f0c2a9e-41d7-4c4e-9b0a-2f3c4d5e6f70 broadcast=false bytes=5 distance=3.0 ok=true
2 events event=send address=5f0c2a9e-41d7-4c4e-9b0a-2f3c4d5e6f70 bytes=42 distance=3.0 ok=true took=1
```

The fields are the ones in [the traffic log](#the-traffic-log). What's in a frame isn't printed: only the kernel reads
the card's `data` queue, for its [sockets](/mcos/networking/).

## Methods

### address() → string

The card's address: its id, which other cards send to.

### send(address, data) → true, or false and why

Sends a frame of at most 8192 bytes to the card with that address (with or without `id:`). Gives
`true` when it was taken, else it fails with one of the two above (through its file, `nil`, the
why, `EINVAL` and the failure). A longer frame fails with
`{why = "limit", of = "frame", max = 8192}`. Sending costs power, taken or
refused: the signal went out, and the refusal is the other card's. The card never tries again itself.

### broadcast(data) → count

Sends a frame to every card in reach and gives how many took it. A longer frame than 8192 bytes
fails with `{why = "limit", of = "frame", max = 8192}`.

### getWake() → string or nil

The wake message, or nil for none.

### setWake([message]) → old message or nil

Sets the message that turns the computer on while it is off. Nil or an empty string clears it. At
most 256 bytes (`{why = "limit", of = "wake_message", max = 256}`). Returns the old message.

### getStrength(), setStrength(blocks)

A WLAN card's signal strength (see [WLAN Cards](/devices/wlan-card/)). On a wired card both fail with
`{why = "denied", reason = "wired", value = ""}`.

## Frames that come

At the board, the oldest frame that came is `board.read(card, "data")`:

| Field | Value |
|---|---|
| `from` | the sender's address |
| `data` | the bytes |
| `distance` | meters; a wired frame's is the length of cable it went along |
| `broadcast` | `true`, only when it was a broadcast |

The queue is lossless: a frame that finds it full is refused to its sender as a `limit`, not dropped.
Frames wait only while the card has power and a program runs on its computer; they go when it stops.

**Wake-on-LAN.** With a wake message set, a card listens while its computer is off. A frame holding
the message anywhere in its data presses the computer's power button, so a UDP datagram carrying it
does. While off, the card accepts only frames containing the wake message. For any other frame,
or if no message is set, the sender gets `unreachable` on a direct send and a broadcast skips
the card in its count. The setting is kept across power
off and saves. This is the mod's own wake message, not a real magic packet.

## The traffic log

Each frame in or out is an entry in the card's `events` queue: at the board, `board.read(card, "events")`; in mcos, the card's
`next`. It's lossy: when it's full the
oldest go, and the next one read says how many did, `lost`. Entries nobody has read yet are saved with
the world. A frame it sent is named after the method that sent it; a frame that came is the card's own
news, `arrived`:

<!-- lua-fragment -->
```lua
{event = "send", address = "5f0c2a9e-...", distance = 3.0, bytes = 42, took = 1, ok = true}
{event = "send", address = "5f0c2a9e-...", distance = 3.0, bytes = 42, took = 0, ok = false,
 why = "limit", of = "data", max = capacity} -- (the other card's queue full)
{event = "send", address = "9a1b2c3d-...", distance = -1, bytes = 42, took = 0, ok = false,
 why = "network", reason = "unreachable", message = "no card in reach"}
{event = "broadcast", bytes = 17, took = 2, ok = true}
{event = "arrived", address = "7e3d1f00-...", broadcast = true, distance = 12.5, bytes = 17, ok = true}
```

| Field | Value |
|---|---|
| `event` | `"send"`, `"broadcast"` (the method that sent it) or `"arrived"` (a frame that came) |
| `address` | the other card's (a send's and an arrived frame's) |
| `distance` | meters between the cards; `-1` for a send that reached no card |
| `broadcast` | an arrived frame's: whether it was a broadcast |
| `bytes` | the frame's size |
| `took` | a send's and a broadcast's: how many cards took it (a send's 1 or 0) |
| `ok` | how it went: `false` with the refusal's `why` and its fields beside it, as `send` answered (`limit`, `network`); a broadcast is always `ok` (best effort) |

## Examples

Each is a complete program: copy it to a computer with a network card and run it with `lua`. For why
they loop without yielding, see [Writing programs](/mcos/programs/). Two computers on one cable can
try the socket ones; [`nc`](/programs/nc/) is a handy other end.

### Log the traffic

Each frame the card sends or gets goes into a log, with the time.

```lua
{% include network-traffic.lua %}
```
[Download network-traffic.lua](/examples/network-traffic.lua)

### A chat over UDP

Broadcasts what's typed, shows what others send. Run it on each computer: `lua network-chat.lua alice`.

```lua
{% include network-chat.lua %}
```
[Download network-chat.lua](/examples/network-chat.lua)

### A TCP echo server

Serves any number of clients at once with one `sys.poll`. Start it with `lua network-echo.lua &`,
then from another computer:

```sh
echo hello | nc <the server card's address> 7
```

```lua
{% include network-echo.lua %}
```
[Download network-echo.lua](/examples/network-echo.lua)

### Wake-on-LAN

The card's `setWake` and `getWake` methods, and a datagram to wake another computer. On
the computer to be woken, `lua network-wol.lua enable letmein`, then `poweroff`; from another,
`lua network-wol.lua <its card's address> letmein`.

```lua
{% include network-wol.lua %}
```
[Download network-wol.lua](/examples/network-wol.lua)
