---
title: Networking
section: mcos
order: 50
---

mcos talks over the network cards with sockets, UDP and TCP, in Linux's shape. A
[network card](/devices/network-card/) sends frames over cables, a [WLAN card](/devices/wlan-card/)
through the air; mcos puts ports, datagrams and connections on top of them. A socket of the domain
`"inet"` is a connection to [the real internet](#the-internet), through an internet card.

## Addresses and interfaces

There is no IP. An address is a card's id (its MAC, in a real card), without the `id:` in front;
[`lsdev -i`](/programs/lsdev/) shows it. The special address `broadcast` means every card the
sender's cards reach. Interfaces are named as Linux names them: `eth0` for the first wired card,
`wlan0` for the first WLAN card. There are no commands for them (no `ifconfig`): the sockets' ioctls
below do the job.

A frame to one of this computer's own cards, or a broadcast, reaches this computer's own sockets
too, as Linux's loopback does.

The card never drops a frame: it takes it, or refuses it at once and says why. The sender gets
`ENOBUFS` when the card on the other end is busy, `EHOSTUNREACH` when no card there takes it, and
`ENETUNREACH` when this computer has no network card.
The card never tries again: that is software's job, and TCP does it. "Taken" is the card's, not the
program's.

A call that has to wait does, as on Linux. On a socket set `O_NONBLOCK`
([`sys.fcntl`](/mcos/sys-api/#sysfcntlfd-command-flags)) it fails at once instead: `EAGAIN` for a `read`, `recvfrom`, `accept`
or `write` with nothing to do yet, `EINPROGRESS` for a `connect`, which goes on by itself. `sys.poll` then says when to ask again:
[below](#a-socket-that-doesnt-wait).

## UDP

A UDP socket is a datagram socket, the default.

```lua
local sys = require("sys")
local s = assert(sys.socket())            -- "dgram" (UDP) is the default
assert(sys.bind(s, 7000))                 -- take datagrams for port 7000
local data, from, port = sys.recvfrom(s)  -- waits for one
sys.sendto(s, data, from, port)           -- answer it
```

- `sys.socket([kind])`: a file descriptor.
- `sys.bind(fd, port)`: the port to take datagrams on; `0` is any free one. A socket that sends
  without being bound is given a port from 32768 to 60999.
- `sys.sendto(fd, data, address, port)`: the bytes sent. At most 8187 bytes go in one datagram (a
  frame holds 8192, and the header takes 5); more fails with `EMSGSIZE`.
- `sys.recvfrom(fd)`: the oldest datagram's data, the sender's address and port; it waits for one. A
  plain `sys.read` takes one datagram's data.
- `sys.recvmsg(fd)`: as `recvfrom`, and a table saying where it came in: `interface` (`eth0`), `to`
  (that card's address) and `distance` (how far it came, in blocks; 0 from this computer).

**UDP has no remote dependency.** A datagram's answer is the card's alone. The other computer's
kernel never answers (there is no ICMP), and it drops what has no socket or no room, as UDP does. A
socket holds up to 212992 bytes unread, Linux's default, each datagram counting 768 beside its data, as Linux counts
its buffers too; past that, the next is dropped.

## TCP

A stream socket gives a byte stream both ways, in order, none lost.

```lua
local sys = require("sys")

-- on one computer: the server
local l = assert(sys.socket("stream"))
assert(sys.bind(l, 8080))
assert(sys.listen(l))
local conn, address, port = assert(sys.accept(l))   -- waits for a connection
print(sys.read(conn))                                -- hello

-- on another: the client, given the server card's address (lsdev -i)
local c = assert(sys.socket("stream"))
assert(sys.connect(c, "<the server card's id>", 8080)) -- waits until it is open
sys.write(c, "hello\n")
sys.shutdown(c)                                      -- no more to send; reading goes on
```

- `sys.listen(fd[, backlog])`: take connections on the port (a port is chosen if none was bound).
  `backlog` and one more may wait to be accepted, as on Linux, and the next is refused (`ECONNREFUSED`). It is 4096 at
  most, Linux's own, and when it's left out.
- `sys.accept(fd)`: a new socket, and the peer's address and port. It waits.
- `sys.connect(fd, address, port)`: waits until the connection is open, refused
  (`ECONNREFUSED`), or no card took it for a while: `EHOSTUNREACH` when none was there, `ETIMEDOUT`
  when the card there stayed busy.
- `sys.shutdown(fd)`: sends the end of the stream; reading goes on.
- `sys.read` and `sys.write` work as on any file; a closed peer reads as the end (an empty string),
  and a write to one fails with `EPIPE`. An end closed with data still unread, or sent more once it's
  closed, resets the connection, as Linux does: the other end's read fails with `ECONNRESET`. A program
  done early that wants its last words read calls `sys.shutdown`, then reads to the end before it closes.

TCP is TCP's shape, kept small for cards that never lose a frame. Segments carry sequence numbers
and acknowledgements, and a receiver says how much room it has (its *window*, 8192 bytes); a sender
never sends more. What a card took arrives, once and in the order it was sent, so TCP never sends
it again. It tries again only what the other card refused as busy, from where it was, so the
stream stays in order.

- A peer that stops reading fills its window, and the sender waits for as long as the peer doesn't
  read: a write blocks, and nothing is reset.
- A peer whose card is gone, or out of reach, ends the connection at the next segment sent to it:
  reads and writes fail with `EHOSTUNREACH`, as Linux reports a peer it can't reach. A connection
  with nothing to send doesn't notice (there is no keepalive), as on Linux.
- A peer that has no such connection (its computer restarted) answers with RST: `ECONNRESET`.
- A SYN no card takes is tried again for a while (a peer whose card isn't there yet), then
  `connect` fails, as an ARP that is never answered does.

A connection opens with SYN, SYN+ACK, ACK, and closes with a FIN each way. A segment for nothing
gets RST. There is no congestion control or `TIME_WAIT`.

Ports are the kernel's, in the frame's data (a frame starts with IP's protocol number, 17 for UDP
and 6 for TCP), so any kernel can put its own protocol on a card. The cards know only addresses.

## A socket that doesn't wait

One loop can serve many sockets, though a [thread](/mcos/threads/) each is simpler. Set each one `O_NONBLOCK`, and let
`sys.poll` say which has something: `IN` for bytes, a datagram or a connection to accept, `OUT` for room to write, or for a
`connect` that's over.

```lua
local sys = require("sys")
local s = assert(sys.socket("stream"))
sys.fcntl(s, "F_SETFL", {O_NONBLOCK = true})
local ok, why, errno = sys.connect(s, "<the server card's id>", 8080)
if errno == "EINPROGRESS" then
  sys.poll({[s] = {OUT = true}}, 5)                                   -- over, one way or the other, or 5 seconds
  ok, why, errno = sys.connect(s, "<the server card's id>", 8080)     -- how it went
end
if ok or errno == "EISCONN" then
  print(sys.read(s))  -- nil, Resource temporarily unavailable, EAGAIN: nothing has come yet
end
```

A `connect` under way, asked again, is `EALREADY`; over, it says how it went, once; after that it's `EISCONN`.

## ioctls

`sys.ioctl(fd, op)` on any socket:

| op | Answers |
|---|---|
| `SIOCGIFCONF` | a list of the interfaces, `{name, address, wireless}` each |

A card's settings are its own methods, ioctls on its file in [/dev](/mcos/dev/) (`network0`):
`setWake` for **Wake-on-LAN** (a card with a wake message listens while its computer is off, and a
frame whose data holds the message presses the power button; see the
[network card](/devices/network-card/)), and a WLAN card's `setStrength`: a frame reaches as far as
its sender's strength, and a send costs more power the farther it reaches (see the
[WLAN card](/devices/wlan-card/)).

```lua
local sys = require("sys")
local card = assert(sys.open("/dev/network0"))
sys.ioctl(card, "setWake", "letmein")
sys.close(card)
```

## Programs

- [`nc`](/programs/nc/): netcat, over TCP or UDP, to send and receive by hand.
- [`rsh`](/programs/rsh/), [`rshd`](/programs/rshd/) and [`rcp`](/programs/rcp/): the remote shell,
  built on TCP: see [Remote shell](/mcos/remote-shell/).
- [`hostname`](/programs/hostname/): a computer's name, which `rsh` finds it by.

## Example: nc

On one computer, listen; on the other, connect to its card's address:

```
$ nc -l 7000
$ echo hi | nc <the first computer's card id> 7000
```

## The internet

The [internet card](/devices/internet-card/) reaches the real internet. A socket of the domain `"inet"` goes through it, and is
used as any other. It uses the computer's first internet card.

### Connecting

```lua
local sys = require("sys")
local s = assert(sys.socket("stream", "inet"))
assert(sys.connect(s, "irc.libera.chat", 6697, {tls = true})) -- waits until it is open
sys.write(s, "NICK steve\r\n")
print(sys.read(s))                                            -- waits for some; "" at the end
sys.close(s)
```

- `sys.connect(fd, host, port[, options])`: waits until the connection is open, or can't be.
  `options.tls` makes it TLS's, the host's certificate checked against its name: the card does that
  part, and the program reads and writes the same bytes either way.
- `sys.read`, `sys.write` and `sys.poll` work as on any stream: a read waits for bytes, and a write for room.
- `sys.close(fd)` waits for nothing: what was written still goes, in the background, as on Linux.
- `sys.shutdown(fd)` says nothing more will be sent, once what was written has gone; what the other end
  sends still comes.

### Taking connections

`sys.bind`, `sys.listen` and `sys.accept` take the connections other computers open to a port of the Minecraft server's:

```lua
local sys = require("sys")
local server = assert(sys.socket("stream", "inet"))
assert(sys.bind(server, 25600))
assert(sys.listen(server))
local visitor, address, port = assert(sys.accept(server))  -- waits for the next
print(sys.read(visitor))
sys.write(visitor, "hello\n")
sys.close(visitor)
```

It's off until the server's operator turns it on, and only on the ports they give (the `internet.listen` settings:
[Settings](/settings/#internet)). Who can reach those ports is for the server's own network to say: its firewall, its router.
The port has to be bound (`EINVAL` without): none is picked for a socket that listens here. There's no TLS for a connection taken.
[A web server](/devices/internet-card/#a-web-server) is a whole program.

### Datagrams

A `"dgram"` socket of this domain is UDP, off too until the operator turns it on (`internet.udp`):

```lua
local sys = require("sys")
local s = assert(sys.socket("dgram", "inet"))
assert(sys.sendto(s, "ping", "udp.example.com", 7))
local ready = sys.poll({[s] = {IN = true}}, 2)        -- UDP promises nothing: don't wait for ever
if ready[s] then
  print(sys.recvfrom(s))                              -- its data, and who sent it
end
```

`sys.bind` gives it a port of the operator's; without, it has any free one from its first `sendto`. A datagram may be lost on
its way, or come twice, and nobody says so. [What time it is](/devices/internet-card/#ask-the-time) is a whole program.

### Its errnos

A failure is `nil`, words, the errno, and the [card's own failure](/devices/internet-card/#failures) fourth,
which says more (why an address is denied):

| errno | When |
|---|---|
| `EAI_NONAME` | no such host |
| `EHOSTUNREACH` | there's no way to the host |
| `ECONNREFUSED`, `ETIMEDOUT` | the host refused it, or never answered |
| `EPROTO` | TLS failed: another's certificate, or no TLS there |
| `EACCES` | the server's operator doesn't allow that address or port, or connections, listening or datagrams at all |
| `EADDRINUSE` | another program, or the server itself, has that port |
| `EMSGSIZE` | a datagram too long |
| `EAGAIN` | as many connecting at once as the card, or the server, takes; or, on a socket set `O_NONBLOCK`, nothing yet |
| `ENOBUFS` | the computer has no memory left for its buffers |
| `ENETUNREACH` | there's no internet card, or it was taken out |
| `ECONNRESET` | a read: the connection broke |
| `EPIPE` | a write: the connection broke (and `SIGPIPE` is sent) |

### HTTP

HTTP and HTTPS are the card's too: the [`http` library](/mcos/sys-api/#http), and
[`wget`](/programs/wget/) and [`curl`](/programs/curl/) built on it.
