---
title: Internet Card
section: Devices
order: 100
---

An internet card makes HTTP and HTTPS requests, TCP connections and UDP datagrams to the real internet, and can take
connections from it. The card speaks HTTP and TLS itself, because a program's Lua cannot do TLS.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `internet` |
| Address | An expansion slot path such as `exp:0` |
| Queues | `events` (its access log; lossy); a request's own, `actions` and `data` (lossless); a connection's own, `actions` and `data` (lossless), `events` (lossy); a listener's own, `actions` (lossless) and `events` (lossy); a UDP port's own, `actions` (lossless) and `data` (lossy) |
| Power | A little at rest (a server setting: see [Settings](/settings/#power-draw)); each request, connection and port opened, and each 4 KiB of a body read, or of a connection's or a UDP port's data read or written, costs power (a server setting: see [Settings](/settings/#power-cost)) |
| Limits | How many requests are open per card and on the server, how much of a body waits unread per request, how big a request's body may be, how much a connection holds, and the timeouts: server settings ([Settings](/settings/#internet)) |
| Info | `kind` (`internet`) |

</div>

## What it can reach

A card is a program running on the server's network, so it is kept to the **public internet**.
Requests to loopback, private, link-local (cloud metadata), CGNAT, multicast and reserved ranges are
refused, in IPv4 and IPv6, and so are some ports. Whether IPv6 is used at all, and whether the server's
own network is reached, are server settings ([Settings](/settings/#internet)). Connections are judged as
requests are. Every address a name resolves to is judged, and the connection opens to
the address that was judged (so a name cannot change its answer between the check and the
connection). Redirects are the program's to follow, so each hop is judged again.

A request cannot set the headers that frame it (`Host`, `Content-Length`, `Connection` and the like),
cannot carry line breaks in a header, and cannot put credentials in its URL. The card sends no
proxies, cookies or server details; it names itself `ModularComputers`.

A server's operator can turn it off, or its connections alone, allow or deny hosts, ranges and ports, and set how much of a
response's body each request holds unread before its download waits for the program (server
settings: see [Settings](/settings/#internet)). When it is off, `request` fails with
`{why = "denied", reason = "disabled", value = ""}`; with only connections off, `connect` does, its
`value` `"connect"`.

Taking connections (`listen`) and datagrams (`openUdp`) are each off until the operator turns them on, and a program
chooses only among the ports they give. Who can reach those ports isn't the card's to judge: whoever the server's own network
lets through, its firewall and its router.

A request has timeouts: to connect, waiting with nothing read, and in all; and a response's status
line and headers together have a most they may take. Each is a server setting (see
[Settings](/settings/#internet)); past one, the request fails (`timed_out`, `headers_too_long`). The
methods are `GET`, `HEAD`, `POST`, `PUT`, `DELETE`, `PATCH` and `OPTIONS`.

## In mcos

A program makes requests with the [`http` library](/mcos/sys-api/#http), which waits for the answer:

```lua
local http = require("http")
local head, body = assert(http.request("https://example.com/"))
print(head.status, body:read())  -- the body, a piece at a time ("": its end)
body:close()
```

and a TCP connection with a [socket](/mcos/networking/#the-internet), read and written as any file:

```lua
local sys = require("sys")
local irc = assert(sys.socket("stream", "inet"))
assert(sys.connect(irc, "irc.libera.chat", 6697, {tls = true}))  -- waits until it has connected
sys.write(irc, "NICK steve\r\n")
print(sys.read(irc))                                              -- waits for some ("": the other end closed)
sys.close(irc)
```

Sockets [take connections](/mcos/networking/#taking-connections) and send [datagrams](/mcos/networking/#datagrams) too. These two
ways are what nearly every program wants.

Under both, the card is used as any device, through its file, `/dev/internet0` (`internet1` for the next card),
whose [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) are its methods by name (below). What
a method answers with is a file of the program's own, a new descriptor: nobody else sees it, and it's closed
with `sys.close`, or as the program ends.

```lua
local sys = require("sys")
local card = assert(sys.open("/dev/internet0"))
local page = assert(sys.ioctl(card, "request", "https://example.com/"))
local result = assert(sys.ioctl(page, "next", "actions"))  -- waits: how the request went, its response or why it failed
if result.ok then
  print(result.result.status)
  repeat
    local piece = assert(sys.read(page))                   -- waits for some of the body; "" at its end
    io.write(piece)
  until piece == ""
end
sys.close(page)
```

| A file answered by | Its bytes, by `sys.read` and `sys.write` | Its [queues](/concepts/queues/), by `next` | Its own ioctls |
|---|---|---|---|
| `request` | read: the body | `actions`, `data` | `close` |
| `connect`, `accept` | read: what comes; write: what to send | `actions`, `data`, `events` | `write`, `shutdown`, `close` |
| `listen` | none | `actions`, `events` | `accept` (waits for a connection), `close` |
| `openUdp` | none (datagrams aren't a stream) | `actions`, `data` | `send`, `close` |

They wait as any file's do, and not at all with [`O_NONBLOCK`](/mcos/dev/#a-file-that-doesnt-wait). `sys.poll` gives `PRI` while a
queue the file is subscribed to has something, and `IN` and `OUT` for its bytes, so one poll waits for many downloads.

The card's own file has no bytes: its [access log](#the-access-log) is its `events`, by `next` or with `evtest`.

## With evtest

[`evtest`](/programs/evtest/) prints each request as it ends, any program's, until Ctrl+C. Here one that worked, and one the card
refused:

```
$ evtest internet0
Device: internet0, type internet, id:b4c871e3-...
Queues: events (lossy)
Testing ... (interrupt to exit)
3 events event=request action=1 method=GET ok=true result.bytes=1256 result.millis=143 result.status=200 url=https://example.com/
7 events event=request action=5 call.args.1=http://127.0.0.1/ call.progress.bytes=0 call.progress.millis=1 call.progress.sent=0 call.progress.status=0 method=GET ok=false reason=loopback url=http://127.0.0.1/ value=127.0.0.1 why=denied
```

The fields are the ones in [the access log](#the-access-log); a connection is a `connect` event. What a request brings isn't printed: a request belongs
to the program that made it.

## Failures

Every failure is a table, `{why, ...}`: a word, and its own fields, every one always there (`""`
when it has nothing to say). A method answers `false, failure` at the board, and `nil, why, errno,
failure` through its file. A log entry, a request's end, has its why's fields beside `why` (below).
A `message` is words for a person, never a string to parse: each reason has its own, and the
server's own error (Java's) never reaches a program; it goes to the server's log.

| why | fields | when |
|---|---|---|
| `bad_argument` | `argument` (its position), `value` (as given), `expected`: `url`, `http`, `host`, `port`, `method`, or `header` | a request or a connection can't be made of it |
| `bad_state` | `of`, `value`, `expected` | a handle already closed (`of = "handle"`, `expected = "open"`); a `shutdown` of a connection not connected, or said already |
| `denied` | `reason`, `value` (what was refused) | not allowed: `disabled` (the card is off, `""`, or what was asked is: `"connect"`, `"listen"`, `"openUdp"`), `port` (a port the operator refuses, or doesn't give a program to listen on or open, `"25"`), `credentials` (the URL), `reserved_header` (the header), or the address judged (`"127.0.0.1"`): `admin` (the operator's deny list), `loopback`, `private`, `link_local`, `shared`, `reserved`, `multicast`, `unspecified`, `documentation`, `teredo`, `ipv6` (the host has only IPv6 addresses, and the server doesn't use them) |
| `limit` | `of`, `max` | `open_requests` (the card's), `body` (its `max` in bytes), `server_requests` (every card's on the server), `memory` (the computer's RAM has no room for a connection's or a UDP port's buffers), `datagram` (longer than UDP takes), `actions` (a UDP port's results unread have filled their queue); each `max` the server's setting as it is ([Settings](/settings/#internet)) |
| `network` | `reason`, `message` (that reason's words) | in transit: `unknown_host` ("host not found"), `connection_refused` ("connection refused"), `timed_out` ("timed out"), `tls` ("secure connection failed"), `connection_lost` ("connection lost"), `no_route` ("no route to host"); or the port is another's: `port_in_use` ("port in use"); or the answer was bad: `not_http` ("not an HTTP response"), `bad_content_length` ("bad Content-Length"), `bad_chunk` ("bad chunked encoding"), `closed_early` ("connection closed early"), `headers_too_long` ("response headers too long") |
| `fault` | `condition`, `part`, `message` | the card itself failed: `internal_error`, part `internet` ("internal error") |

```lua
local full = {why = "limit", of = "open_requests", max = most} -- (most: the server's setting)
local tls = {why = "network", reason = "tls", message = "secure connection failed"}
```

[`wget`](/programs/wget/) and [`curl`](/programs/curl/) are built on these methods, through the
`http` library (`require("http")`, see [the sys library](/mcos/sys-api/)): `http.request(url,
options)` makes a request (`options.method`, `headers`, `body`, `follow` to follow redirects, up to
20, and `device` for a card's file other than the first), and gives the response
`{status, message, headers, url}` and a reader for its body (`reader:read(n)`, `""` at its end;
`reader:close()`), or `nil`, its failure as words (`network timed_out`) and the failure.

## Methods

### request(url[, method[, headers[, body]]]) → handle, number

Starts a request and gives its **handle** and its number at once. The handle is, at the board, a value that
works wherever a device's id does, in mcos a new file descriptor; the response comes as the request's
[result](#a-request), in the handle's `actions`, with the number in its `action`. The method defaults to `GET`, or `POST`
when there is a body. `headers` is a table of names and values. The body is a string. The URL must be
`http` or `https` with a host. It fails when the request cannot be made: `bad_argument` (a URL that
isn't one, isn't `http`, or has no host; a method or a header that isn't one), `denied`
(`disabled`; `port`; `credentials`: they're never sent; `reserved_header`: one the card writes itself), or
`limit` (`body`, `open_requests`, `server_requests`). Whether the address is allowed is judged as
the request runs, and a refusal is the request's failure, `denied` with the address. A request
costs power.

### connect(host, port[, tls]) → handle, number

Opens a TCP connection to `port` of `host` (a name or an address), and gives its **handle** and its number
at once, still connecting: how that went is its [result](#a-connection), in the handle's `actions`. With `tls` true the connection is TLS's, the
host's certificate checked against its name; the program reads and writes the same bytes either way.
It fails when the connection can't be tried: `bad_argument` (`host`, `port`), `denied` (`disabled`,
`port`), or `limit` (`open_requests`, `server_requests`, `memory`). Whether the address is allowed is
judged as it connects.

It counts as one of the card's open requests only while it connects, so a card has as many
connections as its computer's memory holds. Connecting costs power as a request does.

### listen(port) → handle, number

Takes the TCP connections other computers open to `port` of the Minecraft server's, and gives its [handle](#a-listener) and its
number at once. Whether it has the port is its result: another program, or the server itself, may have it (`network`,
`port_in_use`). It fails when it can't be tried: `bad_argument` (`port`) or `denied` (`disabled`; `port`, one the operator
doesn't give: [Settings](/settings/#internet)). Costs power as a request does, as each connection taken does.

### openUdp([port]) → handle, number

Opens a UDP port of the server's, one of the operator's, or any free one with none given, and gives its [handle](#a-udp-port)
and its number at once. Its result says which port it has, `{port}`, or that another has it (`network`, `port_in_use`). It
fails when it can't be tried: `bad_argument`, `denied` (`disabled`, `port`) or `limit` (`memory`). Costs power as a request does.

## A request

### Its queues

| Queue | Holds |
|---|---|
| `actions` | its result, once the response has come: `{seq, event = "request", action, ok = true, result = {status, message, headers}}` (`headers` by name, in lower case); and later its close's, `event = "close"` |
| `data` | the body's bytes as they come; `""` at its end |

`action` is the number the call gave, so a program with several under way knows which a result is of. A 404 is
`ok` too: the server answered. Both queues are lossless: when a request's `data` is full, its download waits for the program to read (its
capacity is a server setting: see [Settings](/settings/#internet)), so a big download goes at the program's
pace. At the board:

<!-- lua-fragment -->
```lua
local _, page, number = board.invoke(card, "request", "https://example.com/")
board.waitForInterrupt(nil, {page, "actions"})
local _, result = board.read(page, "actions")  -- result.action == number
repeat
  board.waitForInterrupt(nil, {page, "data"})
  local ok, piece = board.read(page, "data", 4096)  -- what's there, at most 4096 bytes; "" at the end
until not ok or piece == ""
board.invoke(page, "close")
```

A request that fails before its response has `ok = false` in its result, its why's fields (`denied`,
`network`) beside it, and its `call`. Its `data` says why too, at every read: in mcos that's `nil`, the why, `EIO`
and the failure. One that fails after its response gives what had come of the body first, then why. Reading
the body costs power by the 4 KiB.

A download isn't kept across a world's save: after a load its request is gone, its reads fail with
`{why = "network", reason = "connection_lost"}`, and the access log has its end, saying the same. Ask
again, as after any lost connection.

### close() → number

Stops the request: its connection closes and what it had waiting goes. A request with no response yet
ends `stopped`. The close's own result, by its number, is in `actions`, and once that's read, the handle is
gone. A program closes every request
it makes, finished or not: a card has only so many ([Settings](/settings/#internet)). In mcos that's
`sys.close`, and a program that ends or crashes closes its requests, as it closes its sockets.

## A connection

Nothing of a connection waits: each step answers at once, and its queues say what came of it.

### Its queues

| Queue | Lossless | Holds |
|---|---|---|
| `actions` | yes | how connecting went, `{seq, event = "connect", action, ok = true}` (`action` the number the call gave), and later how its close did, `event = "close"`; one that failed has `ok = false`, its why's fields and its `call` |
| `data` | yes | the bytes that come; `""` once the other end has closed; a failed or broken connection's reads say why, once they've given what came |
| `events` | no | `{seq, event = "buffer", used, capacity}`: how many bytes are still to send, as they fall to half of what it holds, and to none (sent, or dropped as it broke). Only the last is kept |

When `data` is full the other end is held back, as TCP does, so nothing is lost however slowly a program
reads. At the board:

<!-- lua-fragment -->
```lua
local _, irc, number = board.invoke(card, "connect", "irc.libera.chat", 6697, true)
board.waitForInterrupt(nil, {irc, "actions"})
local _, connected = board.read(irc, "actions")  -- connected.action == number
if connected.ok then
  board.invoke(irc, "write", "NICK steve\r\n")
  board.waitForInterrupt(nil, {irc, "data"})
  local ok, bytes = board.read(irc, "data")  -- nil: none yet; "": the other end closed
end
board.invoke(irc, "close")
```

In mcos a [socket](/mcos/networking/#the-internet) does all this, and waits where there's something to wait
for. The card's `connect` ioctl gives the connection itself, as a file:

<!-- lua-fragment -->
```lua
local irc = assert(sys.ioctl(card, "connect", "irc.libera.chat", 6697, true))
local connected = assert(sys.ioctl(irc, "next", "actions"))  -- waits until it has connected, or couldn't
if connected.ok then
  sys.write(irc, "NICK steve\r\n")
  print(sys.read(irc))                                       -- waits for some; "": the other end closed
end
sys.close(irc)
```

### write(data) → number

Gives it bytes to send, and answers how many it took: all of them while there's room, fewer or 0 when
there isn't, and 0 until it's connected. Its `events` say when there's room again. On a connection that
failed or broke, it fails with why. Costs power by the 4 KiB.

### shutdown() → number

Says nothing more will be sent, once what was written has gone: the other end reads its end, and what it sends still comes.
It's how a program says "that's my whole question" to one that answers only then. Its result, in `actions`, says when it has
gone. Not connected, or said already, it fails with `bad_state`; `write` does after it.

### close() → number

Closes it. What's still to send goes first, and its result, in `actions`, says when it has (`ok = false`,
`network`, `timed_out`, its `call.progress.sent` the bytes that went, when the other end stops taking
it). What came and wasn't read is dropped. One still connecting gives up: its `connect` ends `stopped`.
Once its close's result is read, the handle is gone.

In mcos `sys.close`, a socket's too, does the same and waits for nothing, as does the program's end: what it
wrote still goes. To know it all went, use the `connect` ioctl's file, call its `close` ioctl and take its
`next` result before `sys.close`.

### When it's cut off

A connection outlasts the world's autosaves. When its computer unloads, stops or loses power it's
dropped at once, with whatever was still to send. A program that comes back with a load finds it lost:
its reads and writes fail with `{why = "network", reason = "connection_lost"}`.

## A listener

A port the server gives, listened on. Connections wait there, a few at a time ([Settings](/settings/#internet)), till the program
takes each.

| Queue | Lossless | Holds |
|---|---|---|
| `actions` | yes | whether it has the port, `{seq, event = "listen", action, ok = true}`, or `ok = false` and why; later its close's |
| `events` | no | `{seq, event = "connection", waiting}`: another computer connected, and so many wait. Only the last is kept |

At the board:

<!-- lua-fragment -->
```lua
local _, server = board.invoke(card, "listen", 25600)
board.waitForInterrupt(nil, {server, "actions"})
local _, listening = board.read(server, "actions")
while listening.ok do
  local ok, visitor, address, port = board.invoke(server, "accept")
  if ok and visitor then
    board.invoke(visitor, "write", "hello, " .. address .. "\r\n")
    board.invoke(visitor, "close")  -- (what was written goes first)
  else
    board.waitForInterrupt(nil, {server, "events"})
    board.read(server, "events")    -- {event = "connection", waiting = 1}
  end
end
```

In mcos a [socket](/mcos/networking/#taking-connections) does this, its `sys.accept` waiting for the next.

### accept() → handle, address, port

Takes the connection that has waited longest: its handle, [a connection](#a-connection) already connected (it has no
`connect` result), and the other end's address and port. `nil` when none waits. It fails with `limit`, `of = "memory"`, when the
computer has no room for its buffers; the connection waits on.

### close() → number

Gives the port back. Connections not taken yet are turned away; those taken go on.

## A UDP port

Datagrams each way: each a message of its own, with an address. None is promised to arrive, and nobody says when one is lost.

| Queue | Lossless | Holds |
|---|---|---|
| `actions` | yes | its port, `{seq, event = "openUdp", action, ok = true, result = {port}}`, or why it has none; each `send`'s result, and its close's |
| `data` | no | the datagrams that come, `{seq, event = "datagram", address, port, data}`: who sent it, and its bytes. When its room is full, the oldest go, and the next says how many, in `lost` |

At the board:

<!-- lua-fragment -->
```lua
local _, udp = board.invoke(card, "openUdp")
board.waitForInterrupt(nil, {udp, "actions"})
local _, opened = board.read(udp, "actions")  -- opened.result.port
board.invoke(udp, "send", "udp.example.com", 7, "ping")
board.waitForInterrupt(2, {udp, "data"})      -- two seconds: it may never come
local _, datagram = board.read(udp, "data")
if datagram then
  print(datagram.address, datagram.port, datagram.data)
end
board.invoke(udp, "close")
```

In mcos a [`"dgram"` socket](/mcos/networking/#datagrams) does this.

### send(host, port, data) → number

Sends a datagram to `port` of `host`, and answers with its number at once; its result, in `actions`, says when it has gone from
the server, or why it couldn't (`denied`, an address the card may not reach; `network`). Whoever wrote to this port can be
answered; any other host is judged as a request's is. It fails with `bad_argument` or `limit` (`datagram`, `actions`,
`memory`). Costs power by the 4 KiB.

### close() → number

Sends what it was given first, then gives the port back.

Neither a listener nor a UDP port outlasts the computer's unloading, as a connection doesn't: a program that comes back with a load finds
it `connection_lost`, and opens it again.

## The access log

Each request as it ended, each connection as it connected or didn't, and each port listened on or opened for UDP, any program's,
is an entry in the card's `events` queue: a table, by its file's `next` ioctl (at the board, `board.read(card, "events")`).
The queue is lossy: when more come than it holds, the oldest go, and the next says how many did, in `lost`.
Entries nobody has read yet are saved with the world. A request's number (`action`, what its call gave), method and
URL are always there; then how it went:

<!-- lua-fragment -->
```lua
-- done (a 404 is done too: the server answered)
{event = "request", action = 1, ok = true, method = "GET", url = "https://example.com/",
 result = {status = 200, millis = 143, bytes = 1256}}

-- failed: its why's fields beside why, and its call
{event = "request", action = 5, ok = false, method = "GET", url = "https://slow.example/big",
 why = "network", reason = "timed_out", message = "timed out",
 call = {args = {"https://slow.example/big"}, progress = {status = 200, millis = 30012, bytes = 65536, sent = 0}}}

-- closed by its program before its end
{event = "request", action = 9, ok = false, method = "POST", url = "https://api.example.com/upload", why = "stopped",
 call = {args = {"https://api.example.com/upload", "POST", {}, '{"name":"backup-'},
         progress = {status = 0, millis = 410, bytes = 0, sent = 52311}}}
```

A connection's entry has its host, port and whether it's TLS's:

<!-- lua-fragment -->
```lua
{event = "connect", action = 1, ok = true, host = "irc.libera.chat", port = 6697, tls = true, result = {millis = 210}}

{event = "connect", action = 4, ok = false, host = "irc.libera.chat", port = 6697, tls = true,
 why = "network", reason = "timed_out", message = "timed out",
 call = {args = {"irc.libera.chat", 6697, true}, progress = {millis = 2003}}}
```

A port's has its number; a connection a listener takes has no entry of its own:

<!-- lua-fragment -->
```lua
{event = "listen", action = 1, ok = true, port = 25600, result = {millis = 0}}
```

A request's `result` and `progress` are how far it got: `status` (0 when no response came), `millis`, the
`bytes` its body brought, and, when it didn't end done, `sent`, its body's whole size. `call.args`
are its arguments as given, a body cut to its first 16 bytes: it says which request, for working out
what went wrong. Its `method` and `url` are what a program reads, always there (a URL longer than 2 KiB is
cut to that).

Everything stops when the computer loses power or no program runs: requests and connections close.

## Examples

Fetch a page into a file from a shell:

```sh
curl -s https://example.com/ > /home/page.html
wget https://example.com/file.txt
```

Each program below is complete: run it with `lua` on a computer with an internet card.

### Download a file

With the `http` library:
`lua internet-fetch.lua https://example.com/ /home/page.html`.

```lua
{% include internet-fetch.lua %}
```
[Download internet-fetch.lua](/examples/internet-fetch.lua)

### Mirror several files at once

Two at a time, a [thread](/mcos/threads/) each:
`lua internet-mirror.lua https://example.com/files /home/mirror a.txt b.txt c.txt`.

```lua
{% include internet-mirror.lua %}
```
[Download internet-mirror.lua](/examples/internet-mirror.lua)

### Post a file

With the `http` library, following redirects:
`lua internet-post.lua https://example.com/paste /home/note.txt`.

```lua
{% include internet-post.lua %}
```
[Download internet-post.lua](/examples/internet-post.lua)

### Chat on IRC

A socket over TLS, with what's typed, in one poll:
`lua internet-irc.lua irc.libera.chat 6697 steve '#craft'`.

```lua
{% include internet-irc.lua %}
```
[Download internet-irc.lua](/examples/internet-irc.lua)

### A web server

Where the operator [lets programs listen](/settings/#internet), a page for any browser that can reach the server, with a
thread a visitor: `lua internet-web.lua 25600`.

```lua
{% include internet-web.lua %}
```
[Download internet-web.lua](/examples/internet-web.lua)

### Ask the time

The real world's, of a time server, in one datagram each way, asked again when none comes back:
`lua internet-udp.lua pool.ntp.org`.

```lua
{% include internet-udp.lua %}
```
[Download internet-udp.lua](/examples/internet-udp.lua)

### Keep the access log

Every request any program makes goes into a log:
`lua internet-log.lua &`.

```lua
{% include internet-log.lua %}
```
[Download internet-log.lua](/examples/internet-log.lua)
