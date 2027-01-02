-- Internet sockets: TCP and UDP on the real internet, through the internet card, loaded at the first
-- sys.socket(kind, "inet"). What they reach, and whether they may take connections and datagrams at all,
-- is the server's settings' to say (EACCES). Each is a handle of the card's underneath (handle.lua): the
-- card never waits, its queues say how each step went, and a call here waits for what it needs of them.
--
-- "stream", TCP: connect(host, port[, {tls = true}]) waits until it's open, or fails: EAI_NONAME
-- (getaddrinfo's: no such host), ECONNREFUSED, ETIMEDOUT, EPROTO (TLS: not the host's certificate, or no TLS
-- there), EACCES (no such address or port allowed), EAGAIN (as many connecting as the card or the server
-- takes), ENOBUFS (no memory for its buffers), ENETUNREACH (no internet card); after the errno comes the
-- card's own failure, {why, ...}. TLS is the card's part: a program's Lua can't do it. Then it's a byte stream
-- both ways, as any: a read waits for some ("": the other end sends no more), a write for room. shutdown()
-- says no more will be sent, once what was written has gone; a close gives what's unsent to the card, which
-- sends it with nobody waiting, as Linux does.
-- bind(port), listen(), accept() take connections (never TLS's): accept waits for one, and gives its socket,
-- the other end's address and port. The card does both of the first two as it listens, so a port in use is
-- listen's EADDRINUSE.
--
-- "dgram", UDP: bind(port) or the first sendto (a port of the server's picking) opens it; sendto(data, host,
-- port) waits till it has gone, or says why not; recvfrom() (data, address, port), or a read (its data alone)
-- waits for one datagram. What comes and isn't read in time is lost, as UDP's is.
local k = ...

local handle = k.handles()
local fail = handle.fail

local CARD = "internet" -- the card's device type
local MAX_PORT = 65535
local ACTIONS, DATA = "actions", "data"

local inet = {}

-- A failure as an errno: a card that's gone is this computer's way out gone.
local function failed(failure)
  if failure.why == "not_found" or failure.why == "bad_state" then
    return fail("ENETUNREACH", failure)
  end
  return handle.failed(failure)
end

local function isport(port)
  return math.type(port) == "integer" and port >= 1 and port <= MAX_PORT
end

-- A method of the first internet card's that answers a handle: it, opened; or nil and why.
local function start(method, ...)
  for _, device in ipairs(k.devices.list) do
    if device.type == CARD then
      local ok, id, failure = k.invoke(device.id, method, ...)
      if not ok then
        return failed(failure)
      end
      return handle.open(id)
    end
  end
  return fail("ENETUNREACH")
end

-- How the start of what a socket opened went: true; k.BLOCK till the card has said; or nil and why (it's
-- closed then, and another may be tried).
local function settle(socket)
  local stream = socket.stream
  if socket.open then
    return true
  end
  local ok, result = stream.next(ACTIONS)
  if ok == k.BLOCK then
    return k.BLOCK
  elseif not ok or not result.ok then
    stream.close()
    socket.stream = nil
    socket.failure = result
    return failed(result)
  end
  socket.open = true
  return true
end

-- ---- streams ------------------------------------------------------------------------------------

-- A stream socket's state: port (bound), stream (its handle: a connection's, or a listener's: listening),
-- open (how opening it went is known: well), connected (connect has said so), failure (why connecting
-- failed, till connect says it), shut (it sends no more).
local function connection(socket)
  function socket.read(self, n)
    if not socket.stream or socket.listening then
      return fail("ENOTCONN")
    elseif settle(socket) ~= true then
      return socket.stream and k.BLOCK or fail("ENOTCONN")
    end
    local data, failure = socket.stream.read(n)
    if not data then
      return failed(failure)
    end
    return data
  end

  function socket.write(self, data)
    if not socket.stream or socket.listening then
      return fail("ENOTCONN")
    elseif settle(socket) ~= true then
      return socket.stream and k.BLOCK or fail("ENOTCONN")
    elseif socket.shut then
      return fail("EPIPE")
    end
    local took, failure = socket.stream.write(data)
    if took then
      return took
    end
    local _, why, errno = failed(failure)
    if errno == "ECONNRESET" then
      return fail("EPIPE", failure)
    end
    return nil, why, errno, failure
  end

  function socket.events(self, wanted)
    local stream = socket.stream
    if stream and socket.listening then
      return {IN = wanted.IN and socket.open and socket.coming() ~= false} -- (a failure is the accept's to say)
    elseif stream then
      settle(socket)
    end
    if not socket.open or not socket.stream then
      local broke = socket.failure ~= nil
      return {IN = broke, OUT = broke, ERR = broke, HUP = not socket.stream} -- (connecting: nothing yet)
    end
    local over = stream.over
    return {IN = wanted.IN and stream.readable(), OUT = wanted.OUT and (socket.shut or stream.writable()),
      ERR = over ~= nil and over ~= true, HUP = over ~= nil and over ~= true}
  end

  function socket.close()
    if socket.next then
      socket.next[1].close() -- (never accepted)
      socket.next = nil
    end
    if socket.stream then
      socket.stream.close()
      socket.stream, socket.open = nil, false
    end
    return true
  end
  return socket
end

function inet.connect(socket, request, host, port, options)
  if socket.kind ~= "stream" then
    return fail("EOPNOTSUPP")
  elseif socket.connected or socket.listening then
    return fail("EISCONN")
  elseif not socket.stream and not socket.failure then -- (else it's connecting, or has failed: waited for, and said once)
    if type(host) ~= "string" or not isport(port) or options ~= nil and type(options) ~= "table" then
      return fail("EINVAL")
    end
    local stream, why, errno, failure = start("connect", host, port, options ~= nil and options.tls == true)
    if not stream then
      return nil, why, errno, failure
    end
    socket.stream = stream
  end
  if socket.stream then
    if settle(socket) == k.BLOCK then
      return k.BLOCK
    end
  end
  if socket.failure then
    local failure = socket.failure
    socket.failure = nil
    return failed(failure)
  end
  socket.connected = true
  return true
end

function inet.shutdown(socket)
  if socket.kind ~= "stream" or not socket.open or socket.listening then
    return fail("ENOTCONN")
  elseif not socket.shut then
    socket.shut = true
    local ok, _, failure = socket.stream.invoke("shutdown") -- (its result says when all has gone: nobody waits)
    if not ok then
      return failed(failure)
    end
  end
  return true
end

function inet.listen(socket, request)
  if socket.kind ~= "stream" then
    return fail("EOPNOTSUPP")
  elseif socket.stream and not socket.listening then
    return fail("EISCONN")
  elseif socket.listening and socket.open then
    return true
  elseif not socket.port then
    return fail("EINVAL") -- (only the ports the server's settings list take connections: one must be chosen)
  elseif not socket.stream then
    local stream, why, errno, failure = start("listen", socket.port)
    if not stream then
      return nil, why, errno, failure
    end
    socket.stream, socket.listening = stream, true
  end
  -- The next connection, taken from the card and kept till it's accepted (so a poll knows there's one):
  -- whether there is; or nil and why.
  function socket.coming()
    if socket.next then
      return true
    end
    while socket.stream.ready() do
      local ok, id, address, port = socket.stream.invoke("accept")
      if not ok then
        return failed(address)
      elseif id then
        socket.next = {handle.open(id, true), address, port}
        return true
      end
      socket.stream.room = false
    end
    return false
  end
  local ok, why, errno, failure = settle(socket)
  if not ok then
    socket.listening, socket.failure = false, nil
  end
  return ok, why, errno, failure
end

function inet.accept(socket)
  if not socket.listening or not socket.open then
    return fail("EINVAL")
  end
  local ready, why, errno, failure = socket.coming()
  if not ready then
    return errno == nil and k.BLOCK or nil, why, errno, failure
  end
  local stream, address, port = table.unpack(socket.next)
  socket.next = nil
  local new = connection({type = "socket", family = inet, kind = "stream", port = socket.port})
  new.stream, new.open, new.connected = stream, true, true
  return new, address, port
end

-- ---- datagrams ----------------------------------------------------------------------------------

-- Opens a datagram socket's port, waiting till it's open.
local function opened(socket, port)
  if not socket.stream then
    local stream, why, errno, failure = start("openUdp", port)
    if not stream then
      return nil, why, errno, failure
    end
    socket.stream = stream
  end
  local ok, why, errno, failure = settle(socket)
  socket.failure = nil
  return ok, why, errno, failure
end

-- Takes how its sends went: each for the thread waiting for it (k.delivered: it's asked again), or for none
-- (one that didn't wait), a failure said by the socket's next call, as Linux's SO_ERROR. How many.
local function sent(socket)
  local count = 0
  while true do
    local ok, result = socket.stream.next(ACTIONS)
    if ok == k.BLOCK then
      return count
    elseif not ok then -- (it's gone, and every send with it)
      for number, waiting in pairs(socket.sends) do
        socket.sends[number] = waiting == true and result or waiting
      end
      return count
    end
    count = count + 1
    if socket.sends[result.action] then
      socket.sends[result.action] = result
      k.delivered = true
    elseif not result.ok then
      socket.broke = result
    end
  end
end

-- The failure of a send nobody waited for, once.
local function pending(socket)
  if socket.stream and socket.open then
    sent(socket)
  end
  local failure = socket.broke
  socket.broke = nil
  return failure
end

local function datagrams(socket)
  socket.sends = {} -- by a send's number, while a thread waits for it: true, then its result

  local function receive()
    local failure = pending(socket)
    if failure then
      return failed(failure)
    elseif not socket.open then
      return fail("EINVAL") -- (no port: nothing can come)
    end
    local ok, datagram = socket.stream.next(DATA)
    if ok == k.BLOCK then
      return k.BLOCK
    elseif not ok then
      return failed(datagram)
    end
    return datagram.data, datagram.address, datagram.port
  end
  socket.receive = receive

  function socket.read()
    local data, why, errno, failure = receive()
    if not data then
      return nil, why, errno, failure
    end
    return data
  end
  function socket.events(self, wanted)
    return {IN = wanted.IN and socket.open and socket.stream.has(DATA), OUT = true}
  end
  function socket.close()
    if socket.stream then
      socket.stream.close()
      socket.stream, socket.open = nil, false
    end
    return true
  end
  return socket
end

function inet.sendto(socket, request, data, host, port)
  if socket.kind ~= "dgram" then
    return fail("EOPNOTSUPP")
  elseif host == nil then
    return fail("EDESTADDRREQ")
  elseif type(data) ~= "string" or type(host) ~= "string" or not isport(port) then
    return fail("EINVAL")
  end
  if not socket.open then
    local ok, why, errno, failure = opened(socket)
    if ok ~= true then
      return ok, why, errno, failure
    end
  end
  if not request.number then
    local failure = pending(socket)
    if failure then
      return failed(failure)
    end
    local ok, number, refused = socket.stream.invoke("send", host, port, data)
    if not ok and refused.why == "limit" and refused.of == ACTIONS then
      if sent(socket) > 0 then
        k.soon() -- (as many as it holds were on their way, and now fewer)
      end
      return k.BLOCK
    elseif not ok then
      return failed(refused)
    elseif socket.nonblock then
      return #data
    end
    request.number = number
    socket.sends[number] = true
  end
  sent(socket)
  local result = socket.sends[request.number]
  if result == true then
    return k.BLOCK
  end
  socket.sends[request.number] = nil
  if not result.ok then
    return failed(result)
  end
  return #data
end

function inet.recvfrom(socket)
  if socket.kind ~= "dgram" then
    return fail("EOPNOTSUPP")
  end
  return socket.receive()
end

-- ---- either -------------------------------------------------------------------------------------

function inet.socket(kind)
  kind = kind or "dgram"
  local socket = {type = "socket", family = inet, kind = kind}
  if kind == "stream" then
    return connection(socket)
  elseif kind == "dgram" then
    return datagrams(socket)
  end
  return fail("EPROTONOSUPPORT")
end

function inet.bind(socket, request, port)
  if socket.port or socket.open or socket.connected or not isport(port) then
    return fail("EINVAL")
  elseif socket.kind == "stream" then
    socket.port = port
    return port
  end
  local ok, why, errno, failure = opened(socket, port)
  if ok == true then
    socket.port = port
    return port
  end
  return ok, why, errno, failure
end

function inet.recvmsg()
  return fail("EOPNOTSUPP")
end

function inet.ioctl()
  return fail("ENOTTY")
end

return inet
