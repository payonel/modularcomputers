-- Sockets: UDP and TCP over the network cards, loaded at the first sys.socket() (nothing of it is in
-- memory until then). A socket is an open file.
--
-- The cards know only addresses (their ids, as a NIC's MAC): ports, and what a frame carries, are
-- the kernel's, as Linux's (OpenComputers' modem opened ports itself). A frame's data starts with a
-- protocol byte (IP's numbers: 17 UDP, 6 TCP), then the protocol's header. No IP: an address is a
-- card's, and the network is what the cards reach (a wired card's cables, a WLAN card's range).
-- "broadcast" is every card's address (255.255.255.255's role). A frame to one of this computer's
-- own cards, or a broadcast, reaches its own sockets too, as Linux loops them back.
--
-- UDP ("dgram"): bind(port), sendto(data, address, port), recvfrom() (data, address, port), recvmsg()
-- (data, address, port, and where it came in: {interface, to (that card's address), distance}, as
-- recvmsg's IP_PKTINFO says the interface, and a radio's signal), a read takes one datagram's data. Its header: source and destination port (length and checksum are
-- skipped: a frame knows its length, and nothing corrupts one). sendto says when the other card
-- didn't take it (ENOBUFS: it's busy; EHOSTUNREACH); a datagram it took with no socket for it, or
-- no room in the socket's queue (RCVBUF), is dropped there, as UDP's are: "taken" is the card's, not the
-- program's.
--
-- TCP ("stream"): listen(backlog) and accept() (a new socket, the peer's address and port), or
-- connect(address, port); then a byte stream both ways, in order, none lost: segments carry a
-- sequence number and an acknowledgement, a receiver says how much room it has (its window: a
-- sender never sends more). A card never drops a frame: it takes it or says why not at once (busy,
-- unreachable), and never tries again itself. Frames between two cards come in the order sent
-- (each is put in the other card's ring as it's sent), so what a card took arrives, once and in
-- order: TCP never sends it again, and has no retransmission timer, no reordering and no
-- duplicates to handle. It tries again only what no card took: a segment refused busy (the other
-- card's ring full: flow control) goes again in RETRY_TICKS, from where it was, so it keeps its
-- place; a SYN no card was there to take goes again too, and after UNREACHABLE_TICKS connect fails
-- (EHOSTUNREACH, as an ARP that's never answered; ETIMEDOUT when the card was there but refused it
-- as busy all along). Once open, a segment no card was there to take ends the connection at once
-- (EHOSTUNREACH: the peer's card gone or out of reach; ENETUNREACH: this computer's own gone): the
-- card's refusal is the news a lost peer is. A peer that stops reading closes its window, and the
-- sender waits as long as it stays closed (a zero window), with no timer: the peer's window update
-- when it reads again is a segment as any, tried again if refused, so it can't be lost. A
-- connection opens with SYN, SYN|ACK, ACK and closes with a FIN each way (close, or shutdown: no
-- more to send); a segment for nothing gets RST (connect: ECONNREFUSED). Not modeled: congestion
-- control, keepalive, TIME_WAIT, urgent data, options. Its header: protocol, ports, flags,
-- sequence, acknowledgement, window.
--
-- Interfaces are named as Linux's: eth0 for the first wired card, wlan0 for the first WLAN card.
-- The ioctl (by its Linux name): SIOCGIFCONF (the interfaces: {name, address, wireless} each). A
-- card's own settings (its wake message, its signal's strength) are its methods, by its /dev file.
local k, vfs = ...

local UDP, TCP = 17, 6
local UDP_HEADER, UDP_SIZE = ">BI2I2", 5 -- protocol, source port, destination port
local TCP_HEADER, TCP_SIZE = ">BI2I2BI4I4I2", 16 -- protocol, ports, flags, sequence, acknowledgement, window
local SYN, ACK, FIN, RST = 1, 2, 4, 8
local MTU = 8192 -- the most data a card's frame carries
local RCVBUF = 212992 -- bytes a UDP socket holds unread: past it, the next datagram is dropped (Linux's rmem_default)
local OVERHEAD = 768 -- what each datagram counts beside its data (Linux counts its buffers too: a small one's truesize)
local MSS = 2048 -- the most data a TCP segment carries
local WINDOW = 8192 -- what a TCP connection holds received and unread (its window), and unsent
local SOMAXCONN = 4096 -- the most connections wait to be accepted, whatever listen says, and how many may when it says nothing (Linux's)
local RETRY_TICKS = 2 -- a segment the other card refused as busy (its ring full) is tried again this soon: it drains as its kernel reads
local UNREACHABLE_TICKS = 60 -- a SYN no card took for this long: connect fails (no route to the host: ARP's 3 seconds, as Linux's; a peer not up yet is waited for this long)
local SEQ_SPACE = 4294967296 -- sequence numbers are 32 bits
local EPHEMERAL_FIRST, EPHEMERAL_LAST = 32768, 60999 -- the ports given to a socket that sends unbound (Linux's ip_local_port_range)
local MAX_PORT = 65535
local BROADCAST = "broadcast"
local FRAMES = "data" -- a card's queue of the frames that came, which only this reads (init.lua's KERNEL_QUEUES)

local ERRNO = {
  ENOTSOCK = "Socket operation on non-socket",
  ENOBUFS = "No buffer space available",
  EMSGSIZE = "Message too long",
  EPROTONOSUPPORT = "Protocol not supported",
  EADDRINUSE = "Address already in use",
  ENETUNREACH = "Network is unreachable",
  EHOSTUNREACH = "No route to host",
  EDESTADDRREQ = "Destination address required",
  ECONNREFUSED = "Connection refused",
  ECONNRESET = "Connection reset by peer",
  ETIMEDOUT = "Connection timed out",
  ENOTCONN = "Transport endpoint is not connected",
  EISCONN = "Transport endpoint is already connected",
  EOPNOTSUPP = "Operation not supported",
  EPIPE = "Broken pipe",
  ENODEV = "No such device",
  EINVAL = "Invalid argument",
}
local function fail(name)
  return nil, ERRNO[name] or name, name
end

local ports = {[UDP] = {}, [TCP] = {}} -- the sockets that hold a port, by protocol: a UDP socket, a TCP listener or connection
local conns = {} -- TCP connections, by address/local port/remote port
local about = {} -- each card asked once, by id: {address, wireless}, or false (a Bluetooth card: no frames)
local loop = {} -- frames to this computer's own cards, delivered at the next pump: {data, from}
local nics = {} -- the cards' ids, as frames were taken from them (whose interrupt is news here)
local resets = {} -- RSTs the other card refused as busy, tried again: {address, frame}, by address/local port/remote port
local resets_at -- when they're tried again
local nextport = EPHEMERAL_FIRST

-- The network cards on the bus, as interfaces: {name, id, address, wireless} each, in bus order.
local function interfaces()
  local list, counts = {}, {}
  for _, device in ipairs(k.devices.list) do
    if device.type == "network" then
      local card = about[device.id]
      if card == nil then
        local ok, address = board.invoke(device.id, "address")
        local info = board.info(device.id) or {}
        card = ok and address and {address = address, wireless = info.wireless} or false
        about[device.id] = card
      end
      if card then
        local kind = card.wireless and "wlan" or "eth"
        local n = counts[kind] or 0
        counts[kind] = n + 1
        list[#list + 1] = {name = kind .. n, id = device.id, address = card.address, wireless = card.wireless}
      end
    end
  end
  return list
end

-- A free port, for a socket that sends unbound (as Linux picks one, going on from the last).
local function ephemeral(protocol)
  for _ = EPHEMERAL_FIRST, EPHEMERAL_LAST do
    local port = nextport
    nextport = nextport < EPHEMERAL_LAST and nextport + 1 or EPHEMERAL_FIRST
    if not ports[protocol][port] then
      return port
    end
  end
end

-- A frame out: to one of this computer's own cards (looped back), through the card that reaches the
-- address (the card says whether the other took it: ENOBUFS when it was busy, EHOSTUNREACH when no
-- card there was in reach, as an ARP that's never answered), or to every card (a broadcast, as
-- best it can, which loops back too). True, or the error.
local function transmit(address, frame)
  local nics = interfaces()
  if not nics[1] then
    return fail("ENETUNREACH")
  end
  for _, nic in ipairs(nics) do
    if address == nic.address then
      loop[#loop + 1] = {frame, address}
      return true
    end
  end
  if address == BROADCAST then
    for _, nic in ipairs(nics) do
      board.invoke(nic.id, "broadcast", frame)
    end
    loop[#loop + 1] = {frame, nics[1].address}
    return true
  end
  local busy = false
  for _, nic in ipairs(nics) do
    local ok, why = k.invoke(nic.id, "send", address, frame)
    if ok then
      return true
    end
    busy = busy or why == "limit" -- (a card reached, its ring full: ENOBUFS)
  end
  return fail(busy and "ENOBUFS" or "EHOSTUNREACH")
end

-- ---- TCP ----------------------------------------------------------------------------------------

local CLOSED, LISTEN, SYN_SENT, SYN_RCVD, ESTABLISHED = "closed", "listen", "syn-sent", "syn-received", "established"

local function key(address, lport, rport)
  return address .. "/" .. lport .. "/" .. rport
end

-- Arms the kernel's timer for 'at', unless it's due sooner.
local function wake(at)
  if not k.timer or at < k.timer then
    k.timer = at
  end
end

-- The connection's segment refused as busy: tried again in RETRY_TICKS (what to send is the
-- connection's state: what's unsent, an acknowledgement owed, a SYN).
local function retry(c)
  c.timer = c.timer or k.now() + RETRY_TICKS
  wake(c.timer)
end

-- The connection ends: what waits on it hears (reads end, writes fail), and it's forgotten.
local function reset(c, errno)
  c.state, c.error, c.timer = CLOSED, c.error or errno, nil
  conns[c.key] = nil
  if c.owner and ports[TCP][c.lport] == c.owner and not c.owner.listening then
    ports[TCP][c.lport] = nil
  end
end

-- A segment out, carrying what it acknowledges and the room this end has: true when the other card
-- took it. Refused as busy, it's tried again soon; no card there to take it ends the connection
-- (EHOSTUNREACH, or ENETUNREACH: no card here), but a SYN's, tried again until UNREACHABLE_TICKS.
local function segment(c, flags, seq, data)
  local room = WINDOW - #c.inbuf
  local frame = string.pack(TCP_HEADER, TCP, c.lport, c.rport, flags, seq % SEQ_SPACE, c.rcv_nxt % SEQ_SPACE, room) .. (data or "")
  local ok, _, errno = transmit(c.raddr, frame)
  if ok then
    c.advertised, c.owed = room, false -- (what it acknowledges and its room are the peer's now)
    return true
  elseif errno == "ENOBUFS" or c.state == SYN_SENT and errno == "EHOSTUNREACH" then
    c.unreached = errno == "EHOSTUNREACH"
    retry(c)
  else
    reset(c, errno)
  end
  return false
end

-- An acknowledgement (with this end's room), owed until a card takes one.
local function acknowledge(c)
  c.owed = not segment(c, ACK, c.snd_nxt)
end

-- A segment for no connection, answered RST: tried again while the other card is busy, as any.
local function refuse(address, frame)
  local ok, _, errno = transmit(address, frame)
  if not ok and errno == "ENOBUFS" then
    local _, lport, rport = string.unpack(TCP_HEADER, frame)
    resets[key(address, lport, rport)] = {address, frame}
    resets_at = resets_at or k.now() + RETRY_TICKS
    wake(resets_at)
  end
end

-- Whether everything this end is to send, its FIN too, has been acknowledged and the peer's FIN came:
-- the connection is over.
local function finished(c)
  return c.fin_rcvd and c.fin_sent and c.snd_una == c.snd_nxt and #c.out == 0
end

-- Sends what the window lets go: unsent data, a segment at most at a time, then the FIN once
-- everything's sent. A closed window sends nothing: the peer's update, when it reads, sends the rest.
local function output(c)
  if c.state ~= ESTABLISHED then
    return
  end
  while true do
    local inflight = c.snd_nxt - c.snd_una
    local unsent = #c.out - inflight
    local room = math.min(c.peerwnd, WINDOW) - inflight
    if unsent <= 0 or room <= 0 then
      break
    end
    local n = math.min(unsent, room, MSS)
    if not segment(c, ACK, c.snd_nxt, c.out:sub(inflight + 1, inflight + n)) then
      return -- (busy: again soon, from here, so it keeps its place; no card: the connection's over)
    end
    c.snd_nxt = c.snd_nxt + n
  end
  if c.closing and not c.fin_sent and c.snd_nxt - c.snd_una == #c.out and segment(c, FIN | ACK, c.snd_nxt) then
    c.snd_nxt = c.snd_nxt + 1 -- (a FIN takes a sequence number)
    c.fin_sent = true
  end
end

-- Ends a connection with an RST, as Linux does when data comes for a socket its program closed, or
-- it's closed with data unread: the peer hears that nobody will read it (its writes fail EPIPE).
local function abort(c)
  local frame = string.pack(TCP_HEADER, TCP, c.lport, c.rport, RST | ACK, c.snd_nxt % SEQ_SPACE, c.rcv_nxt % SEQ_SPACE, 0)
  reset(c)
  refuse(c.raddr, frame)
end

-- A connection whose program closed its socket (connected or accepted): its FIN goes once what's unsent
-- is sent, but with data unread, it's reset.
local function shut(c)
  c.closing, c.closed = true, true
  if c.state ~= ESTABLISHED then
    reset(c)
  elseif #c.inbuf > 0 then
    abort(c)
  else
    output(c)
    if finished(c) then
      reset(c)
    end
  end
end

-- A new connection: its sequence numbers start where nothing old could be confused for it.
local function newconn(address, lport, rport, owner)
  local isn = (k.now() * 7919 + lport * 31 + rport) % SEQ_SPACE
  local c = {key = key(address, lport, rport), raddr = address, lport = lport, rport = rport, owner = owner,
    snd_una = isn, snd_nxt = isn, rcv_nxt = 0, peerwnd = 0, out = "", inbuf = "", since = k.now()}
  conns[c.key] = c
  return c
end

-- A segment came for this computer's TCP.
local function tcp(data, from)
  if #data < TCP_SIZE then
    return
  end
  local _, sport, dport, flags, seq, ack, wnd = string.unpack(TCP_HEADER, data)
  local payload = data:sub(TCP_SIZE + 1)
  local c = conns[key(from, dport, sport)]
  if not c then
    local listener = ports[TCP][dport]
    if flags & RST ~= 0 then
      return
    elseif flags & SYN ~= 0 and flags & ACK == 0 and listener and listener.listening and #listener.pending <= listener.backlog then
      c = newconn(from, dport, sport, nil)
      c.state, c.rcv_nxt, c.peerwnd, c.listener = SYN_RCVD, seq + 1, wnd, listener
      c.snd_nxt = c.snd_nxt + 1 -- (its SYN|ACK's number: sent now, or tried again from snd_una)
      segment(c, SYN | ACK, c.snd_una)
    else
      -- nothing here for it: refused (or reset), as TCP answers
      refuse(from, string.pack(TCP_HEADER, TCP, dport, sport, RST | ACK, ack, (seq + #payload + 1) % SEQ_SPACE, 0))
    end
    return
  end
  if flags & RST ~= 0 then
    reset(c, c.state == SYN_SENT and "ECONNREFUSED" or "ECONNRESET")
    return
  end
  -- (sequence numbers as this end counts them: the peer's are taken near its own, so they never wrap)
  seq = c.rcv_nxt + (seq - c.rcv_nxt % SEQ_SPACE)
  ack = c.snd_una + ((ack - c.snd_una) % SEQ_SPACE)
  if c.state == SYN_SENT then
    if flags & SYN ~= 0 and flags & ACK ~= 0 and ack == c.snd_nxt then
      c.state, c.snd_una, c.rcv_nxt, c.peerwnd, c.timer = ESTABLISHED, ack, seq + 1, wnd, nil
      acknowledge(c)
    end
    return
  end
  if c.state == SYN_RCVD then
    if flags & ACK == 0 or ack ~= c.snd_nxt then
      return
    end
    c.state, c.snd_una, c.timer = ESTABLISHED, ack, nil
    local listener = c.listener
    c.listener = nil
    if not listener.listening then
      reset(c, "ECONNRESET")
      return
    end
    listener.pending[#listener.pending + 1] = c
  end
  if flags & ACK ~= 0 and ack > c.snd_una and ack <= c.snd_nxt then
    local acked = ack - c.snd_una
    local fin = c.fin_sent and ack == c.snd_nxt and 1 or 0 -- (its FIN's number is acknowledged too)
    c.out = c.out:sub(acked - fin + 1)
    c.snd_una = ack
  end
  c.peerwnd = wnd
  if c.closed and #payload > 0 then
    abort(c) -- (its program closed it: nobody will read this)
    return
  end
  local answer = false
  if #payload > 0 then
    answer = true
    -- (it comes in order and within the room this end gave, from a TCP that keeps to it: a peer
    -- that doesn't loses what it sent past it)
    if seq == c.rcv_nxt and #c.inbuf + #payload <= WINDOW and not c.fin_rcvd then
      c.inbuf = c.inbuf .. payload
      c.rcv_nxt = c.rcv_nxt + #payload
    end
  end
  if flags & FIN ~= 0 and seq + #payload == c.rcv_nxt and not c.fin_rcvd then
    c.fin_rcvd, c.rcv_nxt, answer = true, c.rcv_nxt + 1, true
  end
  if answer then
    acknowledge(c) -- (every data segment, and a FIN, is acknowledged)
  end
  output(c)
  if finished(c) and c.closed then
    reset(c)
  end
end

-- What's due: segments the other card refused as busy, tried again (a SYN not taken for
-- UNREACHABLE_TICKS fails connect), and RSTs refused as busy.
local function timers()
  local now = k.now()
  local soonest
  for _, c in pairs(conns) do
    if c.timer and c.timer <= now then
      c.timer = nil
      if c.state == SYN_SENT and now - c.since > UNREACHABLE_TICKS then
        reset(c, c.unreached and "EHOSTUNREACH" or "ETIMEDOUT")
      elseif c.state == SYN_SENT or c.state == SYN_RCVD then
        segment(c, c.state == SYN_SENT and SYN or SYN | ACK, c.snd_una)
      else
        if c.owed then
          acknowledge(c)
        end
        output(c)
      end
    end
    if c.timer and (not soonest or c.timer < soonest) then
      soonest = c.timer
    end
  end
  if resets_at and resets_at <= now then
    resets_at = nil
    for at, rst in pairs(resets) do
      local ok, _, errno = transmit(rst[1], rst[2])
      if ok or errno ~= "ENOBUFS" then
        resets[at] = nil
      end
    end
    if next(resets) then
      resets_at = now + RETRY_TICKS
    end
  end
  if resets_at and (not soonest or resets_at < soonest) then
    soonest = resets_at
  end
  k.timer = soonest
end

-- ---- receiving ----------------------------------------------------------------------------------

-- A UDP datagram: to the socket bound to its port (dropped when there's none, or its queue is full),
-- with the card it came in on ('to', its address) and how far it came.
local function udp(data, from, to, distance)
  if #data < UDP_SIZE then
    return
  end
  local _, source, port = string.unpack(UDP_HEADER, data)
  local socket = ports[UDP][port]
  if socket and socket.held <= RCVBUF then -- (what it holds before this one, as Linux judges: one always fits an empty queue)
    socket.queue[#socket.queue + 1] = {data:sub(UDP_SIZE + 1), from, source, to, distance}
    socket.held = socket.held + #data - UDP_SIZE + OVERHEAD
  end
end

local function receive(data, from, to, distance)
  local protocol = data:byte(1)
  if protocol == UDP then
    udp(data, from, to, distance)
  elseif protocol == TCP then
    tcp(data, from)
  end
end

-- The frames the cards took (and this computer's own), to their sockets. A card with none raises
-- its interrupt when one comes: the kernel listens (a read or poll waiting, or a connection open).
local function pump()
  while loop[1] do
    local frame = table.remove(loop, 1)
    receive(frame[1], frame[2], frame[2], 0) -- (its own card: it came no distance)
  end
  for _, nic in ipairs(interfaces()) do
    nics[nic.id] = true
    while true do
      local ok, frame = k.take(nic.id, FRAMES)
      if not (ok and frame) then
        break -- (k.take listens for the next)
      end
      receive(frame.data, frame.from, nic.address, frame.distance)
    end
  end
  while loop[1] do
    local frame = table.remove(loop, 1)
    receive(frame[1], frame[2], frame[2], 0)
  end
end

-- The kernel's hooks: a card's interrupt (its frames), and each pass (timers that are due; while a
-- connection is open, the cards are listened to).
function k.raised(source)
  if nics[source] then
    pump()
  end
end

function k.service()
  if not next(conns) and not next(resets) then
    k.timer = nil -- (nothing left to time)
  else
    for _, nic in ipairs(interfaces()) do
      nics[nic.id] = true
      k.listen(nic.id, FRAMES)
    end
    if loop[1] then
      pump()
    end
    if k.timer and k.now() >= k.timer then
      timers()
    end
  end
end

-- ---- sockets ------------------------------------------------------------------------------------

local net = {}

local function bind(socket, port)
  local protocol = socket.kind == "stream" and TCP or UDP
  if port == 0 then
    port = ephemeral(protocol)
  end
  if not port or ports[protocol][port] then
    return fail("EADDRINUSE")
  end
  socket.port = port
  ports[protocol][port] = socket
  return port
end

-- A stream socket's file: its connection's data both ways.
local function streamfile(socket, c)
  socket.conn = c
  c.owner = socket
  function socket.events()
    pump()
    if socket.listening then
      return {IN = #socket.pending > 0}
    end
    local over = c.state == CLOSED
    return {IN = #c.inbuf > 0 or c.fin_rcvd or over, OUT = c.state == ESTABLISHED and #c.out < WINDOW and not c.closing,
      HUP = c.fin_rcvd and (c.closing or over) or over, ERR = c.error ~= nil}
  end
  function socket.read(self, n)
    pump()
    if #c.inbuf > 0 then
      local data = c.inbuf:sub(1, n)
      c.inbuf = c.inbuf:sub(#data + 1)
      if c.state == ESTABLISHED and (c.advertised or 0) < MSS and WINDOW - #c.inbuf >= MSS then
        acknowledge(c) -- room again: the peer hears (a window update)
      end
      return data
    elseif c.fin_rcvd then
      return "" -- the peer's done: the end
    elseif c.error then
      return fail(c.error)
    elseif c.state == CLOSED then
      return ""
    end
    return k.BLOCK
  end
  function socket.write(self, data)
    pump()
    if c.error then
      return fail(c.error == "ECONNRESET" and "EPIPE" or c.error)
    elseif c.closing or c.state == CLOSED then
      return fail("EPIPE")
    elseif c.state ~= ESTABLISHED then
      return k.BLOCK
    end
    local room = WINDOW - #c.out
    if room <= 0 then
      return k.BLOCK
    end
    local taken = data:sub(1, room)
    c.out = c.out .. taken
    output(c)
    return #taken
  end
  return socket
end

-- socket([type]): "dgram" (UDP, the default) or "stream" (TCP).
function net.socket(kind)
  kind = kind or "dgram"
  if kind ~= "dgram" and kind ~= "stream" then
    return fail("EPROTONOSUPPORT")
  end
  local socket = {type = "socket", kind = kind, queue = {}, held = 0}
  if kind == "dgram" then
    function socket.events()
      pump()
      return {IN = #socket.queue > 0, OUT = true}
    end
    -- A read takes one datagram's data (the rest of it past n is lost, as a datagram socket's is).
    function socket.read(self, n)
      local data = net.recvfrom(socket)
      if data == k.BLOCK or not data then
        return data
      end
      return data:sub(1, n)
    end
  else
    function socket.events()
      return {}
    end
  end
  function socket.close()
    if socket.listening then
      socket.listening = false
      for _, c in ipairs(socket.pending) do
        abort(c)
      end
    end
    local c = socket.conn
    if c and c.state ~= CLOSED then
      shut(c)
    end
    local protocol = kind == "stream" and TCP or UDP
    if socket.port and ports[protocol][socket.port] == socket and not (c and c.state ~= CLOSED) then
      ports[protocol][socket.port] = nil
    end
    return true
  end
  return socket
end

-- bind(port): the port it takes datagrams or connections on (0: any free one); the port.
function net.bind(socket, request, port)
  if socket.port or socket.conn then
    return fail("EINVAL")
  elseif math.type(port) ~= "integer" or port < 0 or port > MAX_PORT then
    return fail("EINVAL")
  end
  return bind(socket, port)
end

-- sendto(data, address, port): a UDP datagram; the bytes sent.
function net.sendto(socket, request, data, address, port)
  if socket.kind ~= "dgram" then
    return fail("EOPNOTSUPP")
  elseif type(data) ~= "string" or type(address) ~= "string" or math.type(port) ~= "integer" or port < 1 or port > MAX_PORT then
    return fail(address == nil and "EDESTADDRREQ" or "EINVAL")
  elseif #data + UDP_SIZE > MTU then
    return fail("EMSGSIZE")
  end
  if not socket.port then
    local ok, why, errno = bind(socket, 0)
    if not ok then
      return nil, why, errno
    end
  end
  local ok, why, errno = transmit((address:gsub("^id:", "")), string.pack(UDP_HEADER, UDP, socket.port, port) .. data)
  if not ok then
    return nil, why, errno
  end
  return #data
end

-- recvfrom(): the oldest datagram: its data, the sender's address and port; it waits for one.
function net.recvfrom(socket)
  if socket.kind ~= "dgram" then
    return fail("EOPNOTSUPP")
  end
  pump()
  local datagram = table.remove(socket.queue, 1)
  if not datagram then
    return k.BLOCK
  end
  socket.held = socket.held - #datagram[1] - OVERHEAD
  socket.last = datagram -- (recvmsg's: where it came in)
  return datagram[1], datagram[2], datagram[3]
end

-- recvmsg(): as recvfrom, and where the datagram came in: {interface (eth0...), to (the card's
-- address), distance (how far it came, in blocks)}.
function net.recvmsg(socket)
  local data, from, port = net.recvfrom(socket)
  if data == k.BLOCK or not data then
    return data, from, port
  end
  local datagram = socket.last
  local name
  for _, nic in ipairs(interfaces()) do
    if nic.address == datagram[4] then
      name = nic.name
    end
  end
  return data, from, port, {interface = name, to = datagram[4], distance = datagram[5]}
end

-- listen([backlog]): it takes connections on its port (one is given, if it has none); 'backlog' (SOMAXCONN
-- at most, and when it's left out or negative) and one more may wait to be accepted, as Linux counts them,
-- and the next is refused. Called again, it changes the backlog: those waiting still do.
function net.listen(socket, request, backlog)
  if socket.kind ~= "stream" then
    return fail("EOPNOTSUPP")
  elseif socket.conn then
    return fail("EISCONN")
  elseif backlog ~= nil and math.type(backlog) ~= "integer" then
    return fail("EINVAL")
  end
  if not socket.port then
    local ok, why, errno = bind(socket, 0)
    if not ok then
      return nil, why, errno
    end
  end
  socket.listening, socket.pending = true, socket.pending or {}
  socket.backlog = backlog and backlog >= 0 and math.min(backlog, SOMAXCONN) or SOMAXCONN
  function socket.events()
    pump()
    return {IN = #socket.pending > 0}
  end
  return true
end

-- accept(): the oldest connection made to it, as a new socket, and the peer's address and port; it
-- waits for one.
function net.accept(socket, request)
  if not socket.listening then
    return fail("EINVAL")
  end
  pump()
  local c = table.remove(socket.pending, 1)
  if not c then
    return k.BLOCK
  end
  local conn = streamfile({type = "socket", kind = "stream", queue = {}, port = c.lport, opened = true}, c)
  conn.close = function()
    if c.state ~= CLOSED then
      shut(c)
    end
    return true
  end
  return conn, c.raddr, c.rport
end

-- connect(address, port): a connection to the socket listening there; it waits until it's open
-- (or refused, or no card took its SYN in time: EHOSTUNREACH, or ETIMEDOUT when one there was busy).
-- One still connecting (a call that didn't wait, or that a signal ended) is waited for, and how it went
-- said once; EISCONN after that. A socket whose connect failed may try another.
function net.connect(socket, request, address, port)
  if socket.kind ~= "stream" then
    return fail("EOPNOTSUPP")
  elseif socket.listening or socket.opened then
    return fail("EISCONN")
  elseif type(address) ~= "string" or math.type(port) ~= "integer" or port < 1 or port > MAX_PORT then
    return fail("EINVAL")
  end
  local c = socket.conn
  if not c then
    if not socket.port then
      local ok, why, errno = bind(socket, 0)
      if not ok then
        return nil, why, errno
      end
    end
    c = newconn((address:gsub("^id:", "")), socket.port, port, socket)
    c.state = SYN_SENT
    streamfile(socket, c)
    c.snd_nxt = c.snd_nxt + 1 -- (its SYN's number: sent now, or tried again from snd_una)
    segment(c, SYN, c.snd_una) -- (no card here: closed at once, ENETUNREACH)
  end
  pump()
  if c.state == ESTABLISHED then
    socket.opened = true
    return true
  elseif c.state == CLOSED then
    socket.conn = nil
    ports[TCP][socket.port] = ports[TCP][socket.port] or socket -- (its port is its own still)
    return fail(c.error or "ECONNREFUSED")
  end
  return k.BLOCK
end

-- shutdown(): no more to send (the peer reads its end once it has the rest); reading goes on.
function net.shutdown(socket)
  local c = socket.conn
  if not c or c.state == CLOSED then
    return fail("ENOTCONN")
  end
  c.closing = true
  output(c)
  return true
end

function net.ioctl(socket, op, arg)
  if op == "SIOCGIFCONF" then
    local list = {}
    for i, nic in ipairs(interfaces()) do
      list[i] = {name = nic.name, address = nic.address, wireless = nic.wireless or false}
    end
    return list
  end
  return fail("EINVAL")
end

return net
