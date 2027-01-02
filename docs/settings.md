---
title: Settings
section: Start
order: 2
---
Modular Computers has a few settings a server's admin can change: how many computers run at once,
how long batteries last, what devices' actions cost, how far internet cards reach, and more. This
page lists every one. Other pages say when something is a setting and link here; the values are
only here, as they're the server's to change.

## Editing them

The settings are in `config/modularcomputers.properties` in the game folder (on a server, the
server's). The game writes the file with every setting at its default the first time it starts.
Each line is one setting, `key: value`, under a comment that explains it; lines starting with `#`
are comments.

- Edit the file, then run `/modularcomputers reload` (an operator's command) to read it again
  without a restart, or restart the game.
- A setting missing from the file, or with a value it can't use, takes its default, and the game
  logs a warning saying which. A line whose key isn't a setting is ignored, with a warning
  too. `/modularcomputers reload` shows its warnings, in red,
  to whoever ran it, after its success message.
- A file written by another version of the mod gets the settings it's missing added at the end, at their defaults,
  so new settings show up to edit. What you set is kept.
- A server sends the settings players see (how long batteries last, for charge bars and tooltips,
  and what CPUs and disks draw, for theirs) to each player who joins it, and again at a reload, so a
  player sees the server's, not their own game's.

Draws are in watts (power units a tick), whole numbers. Costs are counted in ticks of a running
[CPU](/hardware/cpu/)'s power, 100 W for a tick (a tier 1 CPU's default draw, and fixed: setting
`power.draw` doesn't change it): `1` costs 100 units, `0.5` half that. Draws and counts are whole
numbers; every other number may be a fraction. `0` makes a draw or a cost free. See [Power](/concepts/power/).

**A changed draw or cost reaches what's already built** at a reload: a device's draw is read each
time its power is counted (every 20 ticks, or at an event), so the ticks since it was last counted
are paid at the new draw. A photomask's buffer is sized from its settings each time it's used, so
a placed one grows or shrinks with them (shrunk, what it held past its new size is gone).

## computer {#computer}

| Setting | Default | What it does | Values |
|---|---|---|---|
| `computer.cpu_cores` | `4` | How many computers run their Lua at once: the server's cores they share. A busy computer runs as fast as its core goes; with more busy computers than cores, they take turns. A computer waiting (for a key, a device, the server) takes no turn. See [Persistence](/concepts/persistence/#what-a-budget-means). | a whole number, 1 or more |

## power.battery {#power-battery}

[Batteries](/hardware/battery/) are rated in Minecraft days (20 minutes each) of a running computer:
its CPU running and its screen. A day is counted at the default draws (a tier 1 CPU running and a
screen, 110 W), so a battery holds a fixed amount of power: with [power.draw](#power-draw) set
higher, a computer runs it down sooner, as a hungrier laptop runs down the same battery sooner.

| Setting | Default | What it does | Values |
|---|---|---|---|
| `power.battery.tier1.duration` | `10` | How many days a full tier 1 battery runs a computer. | a number, 0 or more; 0 never runs out |
| `power.battery.tier2.duration` | `20` | How many days a full tier 2 battery runs a computer. | a number, 0 or more; 0 never runs out |
| `power.battery.tier3.duration` | `0` | How many days a full tier 3 battery runs a computer. | a number, 0 or more; 0 never runs out |
| `power.battery.tier2.recharge_rate` | `0.5` | How fast a tier 2 battery recharges itself while it isn't running anything, as a share of a running computer's draw: `0.5` takes two seconds of rest to charge one second of running, `1` charges as fast as it runs. | a number, 0 or more; 0 turns it off |

## power.rate {#power-rate}

How fast blocks give power, in running CPU ticks each tick.

| Setting | Default | What it does | Values |
|---|---|---|---|
| `power.rate.charging_pad` | `10` | What a [charging pad](/hardware/charging-pad/) gives the robot on it. | a number, 0 or more |

## power.draw {#power-draw}

What devices draw each tick they have power, in watts (power units a tick). Their work costs more
on top: see [power.cost](#power-cost).

| Setting | Default | What it does | Values |
|---|---|---|---|
| `power.draw.cpu.tier1.running` | `100` | A tier 1 [CPU](/hardware/cpu/), each tick it runs. An off CPU draws nothing. | a whole number, 0 or more |
| `power.draw.cpu.tier1.waiting` | `50` | A tier 1 CPU, each tick it waits for an [interrupt](/concepts/interrupts/). | a whole number, 0 or more |
| `power.draw.cpu.tier2.running` | `150` | A tier 2 CPU, each tick it runs. | a whole number, 0 or more |
| `power.draw.cpu.tier2.waiting` | `20` | A tier 2 CPU, each tick it waits. | a whole number, 0 or more |
| `power.draw.cpu.tier3.running` | `200` | A tier 3 CPU, each tick it runs. | a whole number, 0 or more |
| `power.draw.cpu.tier3.waiting` | `5` | A tier 3 CPU, each tick it waits. | a whole number, 0 or more |
| `power.draw.terminal` | `10` | A [screen](/devices/terminal/), each tick it has power. | a whole number, 0 or more |
| `power.draw.sound_card` | `6` | A [sound card](/devices/sound-card/). | a whole number, 0 or more |
| `power.draw.motion_sensor` | `9` | A [motion sensor](/devices/motion-sensor/). | a whole number, 0 or more |
| `power.draw.audio_sensor` | `9` | An [audio sensor](/devices/audio-sensor/). | a whole number, 0 or more |
| `power.draw.network.wired` | `2` | A [network card](/devices/network-card/), at rest. | a whole number, 0 or more |
| `power.draw.network.wireless` | `5` | A [WLAN card](/devices/wlan-card/), at rest (its radio listening). | a whole number, 0 or more |
| `power.draw.internet` | `4` | An [internet card](/devices/internet-card/), at rest. | a whole number, 0 or more |
| `power.draw.disk_station` | `1` | A [Disk Station](/devices/disk-station/), at rest. | a whole number, 0 or more |
| `power.draw.disk.tier1` | `8` | A tier 1 [disk](/devices/disk/). | a whole number, 0 or more |
| `power.draw.disk.tier2` | `5` | A tier 2 disk. | a whole number, 0 or more |
| `power.draw.disk.tier3` | `2` | A tier 3 disk. | a whole number, 0 or more |
| `power.draw.photomask` | `5` | A [photomask](/hardware/photomask/), idling. | a whole number, 0 or more |

## power.cost {#power-cost}

What devices' actions cost, in running CPU ticks.

| Setting | Default | What it does | Values |
|---|---|---|---|
| `power.cost.robot.walk` | `1` | The [bot golem](/hardware/bot-golem/)'s [robotics](/devices/robotics/): each block walked (a part of a block, its part). | a number, 0 or more |
| `power.cost.robot.turn` | `1` | The bot golem: each turn, however far. | a number, 0 or more |
| `power.cost.robot.hand` | `1` | The bot golem: each action with its hand (a use, a swing, a store into a container, a take from one). | a number, 0 or more |
| `power.cost.robot.thrusters` | `5` | The bot golem: each tick its thrusters fire, flying or hovering. | a number, 0 or more |
| `power.cost.photomask.turn` | `1` | A [photomask](/hardware/photomask/): each turn of its work, on a computer's power or its own. A turn of its crank by hand charges a turn of work and its idle draw till its next turn (`power.draw.photomask`), and its buffer holds four cranks. | a number, 0 or more |
| `power.cost.redstone.change` | `1` | A [redstone card](/devices/redstone-card/): each change of an output. | a number, 0 or more |
| `power.cost.robotic_piston.push` | `5` | A [robotic piston](/devices/robotic-piston/) or a [piston card](/devices/piston-card/): each push, extend or retract, for each block it moves, or tried to if the move fails; one block's cost for an arm that moves alone. What a sticky one brings back after a push is paid for too. | a number, 0 or more |
| `power.cost.robotic_piston.flying` | `2` | A piston card in a robot on its thrusters: how many times as much each move costs. | a number, 0 or more |
| `power.cost.field.hold` | `2` | An [energy field card](/devices/energy-field-card/): each tick it holds something. | a number, 0 or more |
| `power.cost.field.move` | `1` | An energy field card: each block it moves what it holds. | a number, 0 or more |
| `power.cost.crafting.craft` | `1` | A [crafting card](/devices/crafting-card/): each craft. | a number, 0 or more |
| `power.cost.crafting.move` | `1` | A crafting card: each move of items (between its slots, into its robot's hand, to or from a container, a pickup, a drop). | a number, 0 or more |
| `power.cost.disk_station.action` | `20` | A [Disk Station](/devices/disk-station/): each action (a format, wipe, clone, install or update). | a number, 0 or more |
| `power.cost.network.wired_send` | `0.1` | A [network card](/devices/network-card/): each frame it sends. | a number, 0 or more |
| `power.cost.network.wireless_send_per_block` | `0.0625` | A [WLAN card](/devices/wlan-card/): each frame it sends, for each block of its strength, so a farther signal costs more. | a number, 0 or more |
| `power.cost.internet.request` | `1` | An [internet card](/devices/internet-card/): each request, and each connection. | a number, 0 or more |
| `power.cost.internet.data` | `0.1` | An internet card: each 4 KiB of a body read, or of a connection's data read or written (a part of 4 KiB costs it whole). | a number, 0 or more |
| `power.cost.terminal.write` | `0.01` | A [screen](/devices/terminal/): each write to it, whatever its length. | a number, 0 or more |

## device {#device}

| Setting | Default | What it does | Values |
|---|---|---|---|
| `device.ring_depth.all` | `512` | How many items each of a device's [queues](/concepts/queues/) holds, its `capacity`. A lossy queue (what the world does, a log) keeps all that comes within a tick, then drops its oldest down to this, and the next one read says how many went (`lost`): raise it if programs lose too many; a lossless one (the results of a program's actions, a network card's frames) then refuses more until a program reads some. | a whole number, 1 or more |
| `device.ring_depth.<type>` | not set | One type's own ring depth, in place of `device.ring_depth.all` (see below). | a whole number, 1 or more |
| `device.disk.open_files` | `1024` | How many files a [disk](/devices/disk/) has open at once, all its computer's programs together. Each costs the server a little memory; none is a file the server itself holds open. | a whole number, 0 or more; 0 is no limit |
| `device.motion_sensor.interval` | `5` | How often a [motion sensor](/devices/motion-sensor/) looks for creatures that moved, in ticks (a tick is a twentieth of a second). | a whole number, 1 or more |
| `device.motion_sensor.threshold` | `0.1` | How far a creature must have moved since a motion sensor's last look to be an event, in blocks along any one way (north and south, east and west, up and down). A creature it didn't see at its last look is always one. | a number, 0 or more; 0 makes every creature it sees at each look an event, moved or not |

**A type's own ring depth is opt-in.** It isn't in the file: add a line for the type you want, named
by its kind as `/sys/class` names it (`device.ring_depth.robotics`, `device.ring_depth.redstone`,
`device.ring_depth.motion`, `device.ring_depth.network`...). A type without its own line takes
`device.ring_depth.all`. So it has no default of its own: its default is everyone's. A [sound card](/devices/sound-card/#events)'s
`events` holds one item whatever these say, as only its last means anything.

## internet {#internet}

[Internet cards](/devices/internet-card/) make HTTP and HTTPS requests, and TCP connections, from the
server. These settings are both's unless they say a request's or a connection's. By default
they reach only the public internet: never the server itself (localhost), its network (10.x,
192.168.x...), link-local addresses (169.254.x, where a cloud machine keeps its metadata), or other
private and reserved ranges.

| Setting | Default | What it does | Values |
|---|---|---|---|
| `internet.enabled` | `true` | Whether internet cards work at all. Off, every request and connection is refused. | `true` or `false` |
| `internet.tcp` | `true` | Whether programs may open raw TCP connections (an IRC client, say), not only make HTTP requests. Off, `connect` is refused. | `true` or `false` |
| `internet.lan` | `false` | Whether the server's own network is reached (10.x, 172.16-31.x, 192.168.x). Never the server itself, nor link-local addresses. | `true` or `false` |
| `internet.ipv6` | `false` | Whether IPv6 addresses are used. Off, a host is reached by its IPv4 addresses; one with none is refused: `denied`, `reason = "ipv6"`. | `true` or `false` |
| `internet.allow` | nothing | Hosts, domains or ranges reached though they'd be refused: a LAN service you mean computers to use. | a comma-separated list: hosts, domains (`.example.com`), ranges (`203.0.113.0/24`) |
| `internet.deny` | nothing | Hosts, domains or ranges also refused. A deny wins over an allow. | a comma-separated list, as `internet.allow` |
| `internet.deny_ports` | `25` | Ports refused on any host. 25 is where mail servers take mail: no spam from this server. | a comma-separated list of ports |
| `internet.listen` | `false` | Whether programs may take TCP connections from other computers, on this server's ports (a web server in the world). Who reaches those ports is the server's network's to say (its firewall, its router): cards take whoever comes. Off, `listen` is refused. | `true` or `false` |
| `internet.udp` | `false` | Whether programs may send and take UDP datagrams. What comes is from whoever reaches the port, as `internet.listen`'s. Off, `openUdp` is refused. | `true` or `false` |
| `internet.listen_ports` | `25600-25699` | The server's ports a program may choose, to listen on or for UDP; any other is refused: `denied`, `reason = "port"`. A UDP port a program doesn't choose is any free one. | a comma-separated list of ports and ranges |
| `internet.listen_backlog` | `8` | How many connections wait on each port for the program to accept them. One more is turned away. | a whole number, 1 or more |
| `internet.response_buffer_kib` | `64` | How much of a response's body each request holds unread, in KiB, before its download waits for the program to read it. | a whole number, 1 or more |
| `internet.connection_buffer_kib` | `16` | How much a connection holds each way, in KiB: what came and waits for the program, and what the program wrote and waits to go; and how much of what came a UDP port does. It's the computer's own memory; without room for it, `connect`, `accept` and `openUdp` are refused: `limit`, `of = "memory"`. | a whole number, 1 or more |
| `internet.connect_timeout` | `2` | How long connecting may take, in seconds, TLS included. Past it, the request or the connection fails, `timed_out`. | a number, 0 or more; 0 is no limit |
| `internet.read_timeout` | `2` | How long a request may wait with nothing read from the server, in seconds. Past it, the request fails, `timed_out`. | a number, 0 or more; 0 is no limit |
| `internet.write_timeout` | `2` | How long a closed connection may go on with the other end taking nothing of what's left to send, in seconds. Past it, the rest is dropped, and its close ends `timed_out`. | a number, 0 or more; 0 is no limit |
| `internet.request_timeout` | `600` | How long a request may take in all, from its start to its end, in seconds, the time its download waits for the program to read counted. Past it, the request fails, `timed_out`. | a number, 0 or more; 0 is no limit |
| `internet.max_header_kib` | `64` | The most a response's status line and headers may take together, in KiB. Past it, the request fails, `headers_too_long`. | a whole number, 1 or more |
| `internet.max_upload_kib` | `1024` | The most a request's own body (what it sends) may be, in KiB. Past it, the request isn't made: `limit`, `of = "body"`, its `max` this in bytes. | a whole number, 1 or more |
| `internet.requests_per_card` | `2` | How many requests a card has open at once, a connection counted while it connects and never once it has; a computer that wants more takes another card. Past it, neither is made: `limit`, `of = "open_requests"`. | a whole number, 0 or more; 0 is no limit |
| `internet.requests_per_server` | `64` | How many requests run at once on the whole server, every card's, connections counted while they connect (each runs on a thread of its own). Past it, neither is made: `limit`, `of = "server_requests"`. | a whole number, 0 or more; 0 is no limit |

## robot {#robot}

The [bot golem](/hardware/bot-golem/) and its [robotics](/devices/robotics/). What its robotics
costs is under [power.cost](#power-cost).

| Setting | Default | What it does | Values |
|---|---|---|---|
| `robot.pathfinding_range` | `96` | How far its pathfinding searches, in blocks walked. Where something stops a walk, it searches once, within this, for its way back onto its line past it; none found, the walk ends blocked. A walk itself goes however far it's told. A flight's way is found whole within this, or not at all. | a whole number, 1 or more |
| `robot.turn_speed` | `18` | How fast it turns, in degrees a tick (a tick is a twentieth of a second): 18 turns a right angle in five ticks. | a number more than 0 |
