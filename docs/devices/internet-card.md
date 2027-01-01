---
title: Internet Card
section: Devices
order: 100
---

An internet card makes HTTP and HTTPS requests, and TCP connections, to the real internet. The card
speaks HTTP and TLS itself, because a program's Lua cannot do TLS.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `internet` |
| Address | An expansion slot path such as `exp:0` |
| Queues | `events` (its access log; lossy); a request's own, `actions` and `data` (lossless); a connection's own, `actions` and `data` (lossless), `events` (lossy) |
| Power | A little at rest (a server setting: see [Settings](/settings/#power-draw)); each request and connection, and each 4 KiB of a body read, or of a connection's data read or written, costs power (a server setting: see [Settings](/settings/#power-cost)) |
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

Under both, the card is used as any device: through its file, `/dev/internet0` (`internet1` for the next card),
whose ioctls are its methods by name (below), in any open mode. They
[never wait](/mcos/dev/#a-devices-methods-are-its-ioctls), so a program that uses them waits with `sys.poll`:

```lua
local sys = require("sys")
local card = assert(sys.open("/dev/internet0"))
local page = assert(sys.ioctl(card, "request", "https://example.com/"))

-- The next thing in a queue of the request's, waiting for it.
local function take(queue)
  sys.poll({[page] = {PRI = true, queues = {queue}}})
  return assert(sys.ioctl(page, "read", queue))
end
local result = take("actions")             -- how the request went: its response, or why it failed
if result.ok then
  print(result.result.status, take("data"))  -- the body, a piece at a time ("": its end)
end
sys.close(page)
```

A request is a file of the program's own, a new descriptor, as a connection is: nobody else sees it, and
it's closed with `sys.close`, or as the program ends. Its ioctls are `read` and `listen` on its two
[queues](/concepts/queues/), and `close`; `sys.read` and `sys.write` on it fail with `EINVAL`.
`sys.poll` gives it `PRI` while either queue has something (`listen` says which it's polled for), so one
poll waits for many downloads.

Reading the file gives its **access log**, a line for each request as it ended, as a web server's:
the method, the URL, the status (or `-` and why it failed: its why and its fields' values), how long it
took and the bytes it brought. A request its program closed before its end is there too, as
`stopped`.

```
GET https://example.com/ 200 143ms 1256
POST https://example.com/paste 201 310ms 42
GET http://10.0.0.1/ - 2ms 0 denied private 10.0.0.1
CONNECT irc.libera.chat:6697 ok 210ms
```

A connection has one line, as it connected or didn't: `CONNECT`, its host and port, `ok` (or `-`, and
why after the time), and how long it took.

- **Reading** gives the next line; with none waiting, a read waits for one. `cat /dev/internet0`
  shows them as they come (Ctrl+C stops it). The card keeps as many as its `events` queue holds:
  when more come, the oldest go, and the next one read says how many did (a `lost n` line
  before it). They go when the computer stops.
- **Writing** is refused: opening it for writing fails with `EACCES`.
- **poll:** `IN` and `PRI` while a line of the log waits. A request has its own descriptor to poll.

An ioctl's answer is the method's (a handle as a descriptor, then its number). A method's failure is
`nil`, its why, `EINVAL` (`EIO` for a `fault`), and the failure itself (below); a card that has gone is `ENODEV`.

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
to the program that made it. `cat /dev/internet0` prints the same log, shorter.

## Failures

Every failure is a table, `{why, ...}`: a word, and its own fields, every one always there (`""`
when it has nothing to say). A method answers `false, failure` at the board, and `nil, why, errno,
failure` through its file. A log entry, a request's end, has its why's fields beside `why` (below).
A `message` is words for a person, never a string to parse: each reason has its own, and the
server's own error (Java's) never reaches a program; it goes to the server's log.

| why | fields | when |
|---|---|---|
| `bad_argument` | `argument` (its position), `value` (as given), `expected`: `url`, `http`, `host`, `port`, `method`, or `header` | a request or a connection can't be made of it |
| `bad_state` | `of`, `value`, `expected` | a request or a connection already closed (`of = "handle"`, `expected = "open"`) |
| `denied` | `reason`, `value` (what was refused) | not allowed: `disabled` (the card is off, `""`, or connections are, `"connect"`), `port` (a port the operator refuses, `"25"`), `credentials` (the URL), `reserved_header` (the header), or the address judged (`"127.0.0.1"`): `admin` (the operator's deny list), `loopback`, `private`, `link_local`, `shared`, `reserved`, `multicast`, `unspecified`, `documentation`, `teredo`, `ipv6` (the host has only IPv6 addresses, and the server doesn't use them) |
| `limit` | `of`, `max` | `open_requests` (the card's), `body` (its `max` in bytes), `server_requests` (every card's on the server), `memory` (the computer's RAM has no room for a connection's buffers); each `max` the server's setting as it is ([Settings](/settings/#internet)) |
| `network` | `reason`, `message` (that reason's words) | in transit: `unknown_host` ("host not found"), `connection_refused` ("connection refused"), `timed_out` ("timed out"), `tls` ("secure connection failed"), `connection_lost` ("connection lost"); or the answer was bad: `not_http` ("not an HTTP response"), `bad_content_length` ("bad Content-Length"), `bad_chunk` ("bad chunked encoding"), `closed_early` ("connection closed early"), `headers_too_long` ("response headers too long") |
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
for. To do it yourself, the card's `connect` ioctl gives a file descriptor of the program's own, used as a
request's is: its `read` ioctl gives a queue's next item (`nil`: none yet), `listen` says which queues
`sys.poll` gives `PRI` for, and its methods are ioctls.

<!-- lua-fragment -->
```lua
local irc = assert(sys.ioctl(card, "connect", "irc.libera.chat", 6697, true))
sys.poll({[irc] = {PRI = true, queues = {"actions"}}})  -- waits until it has connected, or couldn't
local connected = sys.ioctl(irc, "read", "actions")
sys.ioctl(irc, "write", "NICK steve\r\n")
sys.poll({[irc] = {PRI = true, queues = {"data"}}})     -- waits for some
local bytes = sys.ioctl(irc, "read", "data")
sys.close(irc)
```

### write(data) → number

Gives it bytes to send, and answers how many it took: all of them while there's room, fewer or 0 when
there isn't, and 0 until it's connected. Its `events` say when there's room again. On a connection that
failed or broke, it fails with why. Costs power by the 4 KiB.

### close() → number

Closes it. What's still to send goes first, and its result, in `actions`, says when it has (`ok = false`,
`network`, `timed_out`, its `call.progress.sent` the bytes that went, when the other end stops taking
it). What came and wasn't read is dropped. One still connecting gives up: its `connect` ends `stopped`.
Once its close's result is read, the handle is gone.

In mcos `sys.close`, a socket's too, does the same and waits for nothing, as does the program's end: what it
wrote still goes. To know it all went, use the `connect` ioctl's descriptor, call its `close` ioctl and read
`actions` before `sys.close`.

### When it's cut off

A connection outlasts the world's autosaves. When its computer unloads, stops or loses power it's
dropped at once, with whatever was still to send. A program that comes back with a load finds it lost:
its reads and writes fail with `{why = "network", reason = "connection_lost"}`.

## The access log

Each request as it ended, and each connection as it connected or didn't, any program's, is an entry in the card's `events` queue: what its file reads
as a line, and the file's `read` ioctl (at the board, `board.read(card, "events")`) gives as a table.
Entries nobody has read yet are saved with the world. Its number (`action`, what its call gave), method and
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

### Keep the access log

Through the card's file, every request any program makes goes into a log:
`lua internet-log.lua &`.

```lua
{% include internet-log.lua %}
```
[Download internet-log.lua](/examples/internet-log.lua)
