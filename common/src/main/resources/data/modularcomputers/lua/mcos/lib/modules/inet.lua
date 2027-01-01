-- Internet sockets: TCP connections to the real internet, through the internet card, loaded at the
-- first sys.socket("stream", "inet"). The card connects, and does TLS's part when it's asked to
-- (connect's {tls = true}): a program's Lua can't. What it may reach is the card's policy.
--
-- connect(host, port[, {tls = true}]) waits until it's open, or fails: EAI_NONAME (getaddrinfo's: no
-- such host), ECONNREFUSED, ETIMEDOUT, EPROTO (TLS: not the host's certificate, or no TLS there), EACCES
-- (the server's operator allows no such address, port, or connection), EAGAIN (as many connecting as
-- the card or the server takes), ENOBUFS (no memory for its buffers), ENETUNREACH (no internet card);
-- after the errno comes the card's own failure, {why, ...}. Then it's a byte stream both ways, as any: a
-- read waits for some ("": the other end closed), a write for room. A close gives what's unsent to the
-- card, which sends it with nobody waiting, as Linux does. Only connections out: it takes none, and has
-- no datagrams, no half close.
--
-- The card never waits: its handle's queues say how each step went ("actions"), what came ("data") and
-- when there's room to write ("events"), and a call that waits listens to the one it's found empty.
local k = ...

local CARD = "internet" -- the card's device type
local MAX_PORT = 65535

local ERRNO = {
  EAI_NONAME = "Name or service not known",
  EACCES = "Permission denied",
  EAGAIN = "Resource temporarily unavailable",
  ECONNREFUSED = "Connection refused",
  ECONNRESET = "Connection reset by peer",
  EINVAL = "Invalid argument",
  EIO = "Input/output error",
  EISCONN = "Transport endpoint is already connected",
  ENETUNREACH = "Network is unreachable",
  ENOBUFS = "No buffer space available",
  ENOTCONN = "Transport endpoint is not connected",
  ENOTTY = "Inappropriate ioctl for device",
  EOPNOTSUPP = "Operation not supported",
  EPIPE = "Broken pipe",
  EPROTO = "Protocol error",
  EPROTONOSUPPORT = "Protocol not supported",
  ETIMEDOUT = "Connection timed out",
}
local function fail(name, failure)
  return nil, ERRNO[name] or name, name, failure
end

-- The card's failures as errnos: a network's by its reason, a limit's by what it's of, else by why.
local REASONS = {unknown_host = "EAI_NONAME", connection_refused = "ECONNREFUSED", timed_out = "ETIMEDOUT", tls = "EPROTO",
  connection_lost = "ECONNRESET"}
local LIMITS = {memory = "ENOBUFS", open_requests = "EAGAIN", server_requests = "EAGAIN"}
local WHYS = {denied = "EACCES", bad_argument = "EINVAL", bad_state = "ENETUNREACH", not_found = "ENETUNREACH"} -- (its card gone: this computer's way out)
local function failed(failure)
  return fail(REASONS[failure.reason] or LIMITS[failure.of] or WHYS[failure.why] or "EIO", failure)
end

local inet = {}

-- socket(kind): "stream" alone.
function inet.socket(kind)
  if kind ~= "stream" then
    return fail("EPROTONOSUPPORT")
  end
  local socket = {type = "socket", family = inet, kind = kind}
  -- handle: its connection, connected: it's open, room: at least as much as it can take to send,
  -- over: nothing more comes (true: the end; else why, a failure).

  -- The next item of one of its connection's queues: nil and the kernel listening, with none yet.
  local function take(queue, n)
    local ok, item, failure = k.read(socket.handle, queue, n)
    if ok and item == nil then
      k.listen(socket.handle, queue)
    end
    return ok, item, failure
  end

  -- Hears how much room there is, as far as the card has said: whether a write may go now (one that
  -- can't be told fails, saying why: it doesn't wait).
  local function hear()
    local ok, event = take("events")
    if event or not ok then
      socket.room = ok and event.capacity - event.used or 1
    end
    return not ok or event ~= nil
  end

  function socket.read(self, n)
    if not socket.connected then
      return fail("ENOTCONN")
    elseif socket.over == true then
      return ""
    end
    local ok, data, failure = take("data", n)
    if not ok then
      socket.over = failure
      return failed(failure)
    elseif data == "" then
      socket.over = true
    end
    return data or k.BLOCK
  end

  function socket.write(self, data)
    if not socket.connected then
      return fail("ENOTCONN")
    elseif data == "" then
      return 0
    end
    repeat
      local ok, took, failure = k.invoke(socket.handle, "write", data:sub(1, socket.capacity))
      if not ok then
        local _, why, errno = failed(failure)
        if errno == "ECONNRESET" then
          return fail("EPIPE", failure)
        end
        return nil, why, errno, failure
      elseif took > 0 then
        socket.room = math.max(0, socket.room - took)
        return took
      end
    until not hear()
    return k.BLOCK
  end

  function socket.events(self, wanted)
    if not socket.connected then
      return {HUP = true}
    end
    local state = {}
    if wanted.IN then
      state.IN = socket.over ~= nil or board.waitForInterrupt(0, {socket.handle, "data"})[socket.handle] ~= nil -- (a look: it takes nothing)
      if not state.IN then
        k.listen(socket.handle, "data")
      end
    end
    if wanted.OUT then
      if socket.room == 0 then
        hear()
      end
      state.OUT = socket.room > 0
    end
    if socket.over and socket.over ~= true then
      state.ERR, state.HUP = true, true
    end
    return state
  end

  function socket.close()
    if socket.handle then
      k.invoke(socket.handle, "close") -- (its card gone, or it's over: nothing to do)
      socket.handle, socket.connected = nil, false
    end
    return true
  end
  return socket
end

function inet.connect(socket, request, host, port, options)
  if socket.connected then
    return fail("EISCONN")
  elseif not socket.handle then -- (else it's connecting: waited for, again after a signal)
    if type(host) ~= "string" or math.type(port) ~= "integer" or port < 1 or port > MAX_PORT
      or options ~= nil and type(options) ~= "table" then
      return fail("EINVAL")
    end
    local card
    for _, device in ipairs(k.devices.list) do
      if device.type == CARD then
        card = device.id
        break
      end
    end
    if not card then
      return fail("ENETUNREACH")
    end
    local ok, handle, failure = k.invoke(card, "connect", host, port, options ~= nil and options.tls == true)
    if not ok then
      return failed(failure)
    end
    socket.handle = handle
  end
  local ok, result, failure = k.read(socket.handle, "actions")
  if ok and result == nil then
    k.listen(socket.handle, "actions")
    return k.BLOCK
  elseif not ok or not result.ok then
    socket.close() -- (another connect may be tried)
    return failed(failure or result)
  end
  local data = (board.queues(socket.handle) or {}).data
  socket.capacity = data and data.capacity or 1 -- (as much each way)
  socket.room, socket.connected = socket.capacity, true
  return true
end

local function unsupported()
  return fail("EOPNOTSUPP")
end
for _, name in ipairs({"bind", "listen", "accept", "sendto", "recvfrom", "recvmsg", "shutdown"}) do
  inet[name] = unsupported
end

function inet.ioctl()
  return fail("ENOTTY")
end

return inet
