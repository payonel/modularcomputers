-- Handles: what a device's method answers for something under way (an internet card's request, its
-- connection, its listener, its UDP port), an id as any with queues and methods of its own. Loaded at the
-- first, by devfs (an ioctl's answer that's a handle is a file of the program that asked) and by inet
-- (an internet socket is one underneath).
--
-- open(id[, started]): the kernel's end of one, which both use. Its bytes, for one that has them (a lossless
-- queue "data": a request's body, a connection's both ways): read(n), write(data); its items, next(queue, n);
-- each k.BLOCK when it would wait, the kernel then listening to the queue found empty. The card never waits:
-- "actions" says how what was asked of it went, "events" when there's room to write or somebody to accept.
-- 'started': it's open already (one a listener accepted), no connect to wait for.
-- file(id): it as a file: sys.read and sys.write, its bytes (EINVAL: it has none); its ioctls, its own methods by
-- name, and next and subscribe, as any device's file.
local k, dev = ...

local DATA, EVENTS, ACTIONS = "data", "events", "actions"

local ERRNO = {
  EACCES = "Permission denied",
  EADDRINUSE = "Address already in use",
  EAGAIN = "Resource temporarily unavailable",
  EAI_NONAME = "Name or service not known",
  EBUSY = "Device or resource busy",
  ECONNREFUSED = "Connection refused",
  ECONNRESET = "Connection reset by peer",
  EINVAL = "Invalid argument",
  EIO = "Input/output error",
  EISCONN = "Transport endpoint is already connected",
  EMSGSIZE = "Message too long",
  ENETUNREACH = "Network is unreachable",
  ENODEV = "No such device",
  ENOBUFS = "No buffer space available",
  ENOTCONN = "Transport endpoint is not connected",
  ENOTTY = "Inappropriate ioctl for device",
  EOPNOTSUPP = "Operation not supported",
  EPIPE = "Broken pipe",
  EPROTO = "Protocol error",
  EPROTONOSUPPORT = "Protocol not supported",
  ETIMEDOUT = "Connection timed out",
  EDESTADDRREQ = "Destination address required",
  EHOSTUNREACH = "No route to host",
}

local handle = {}

-- A call's failure: nil, its errno's words, the errno, and the card's own failure after them.
function handle.fail(name, failure)
  return nil, ERRNO[name] or name, name, failure
end
local fail = handle.fail

-- A failure as an errno: a network's by its reason, a limit's by what it's of, else by why.
local REASONS = {unknown_host = "EAI_NONAME", connection_refused = "ECONNREFUSED", timed_out = "ETIMEDOUT", tls = "EPROTO",
  connection_lost = "ECONNRESET", port_in_use = "EADDRINUSE", no_route = "EHOSTUNREACH"}
local LIMITS = {memory = "ENOBUFS", open_requests = "EAGAIN", server_requests = "EAGAIN", datagram = "EMSGSIZE"}
local WHYS = {denied = "EACCES", bad_argument = "EINVAL", bad_state = "EINVAL", not_found = "ENODEV"}
function handle.failed(failure)
  return fail(REASONS[failure.reason] or LIMITS[failure.of] or WHYS[failure.why] or "EIO", failure)
end
local failed = handle.failed

function handle.open(id, started)
  local queues = {} -- by name: whether it's lossless
  local capacity = 1 -- of its bytes, as much each way
  for name, queue in pairs(board.queues(id) or {}) do
    queues[name] = queue.lossless
    if name == DATA then
      capacity = math.max(1, queue.capacity)
    end
  end
  local held = {} -- by queue: an item taken to learn what it says, still the program's to be given
  -- bytes: it has any; writes: both ways (its events say when there's room); over: nothing more comes (true: the end;
  -- else why, a failure); room: false once a write found none, till it's news.
  local self = {id = id, queues = queues, bytes = queues[DATA] == true, room = true, over = nil, started = started}
  self.writes = self.bytes and queues[EVENTS] ~= nil

  -- A queue found empty: the kernel listens to it, and it isn't looked at again till something may have come
  -- (the next tick, an idle wait's end, or a call of this program's on it), so what waits on it costs a
  -- busy computer a call a tick at most.
  local empty = {} -- by queue: {the tick, the idle waits ended}, as it was found so
  local function isempty(queue)
    empty[queue] = {k.now(), k.idled}
    k.listen(id, queue)
  end
  local function isquiet(queue)
    local found = empty[queue]
    if found and found[1] == k.now() and found[2] == k.idled then
      k.listen(id, queue)
      return true
    end
    return false
  end

  -- A method of it, as k.invoke.
  function self.invoke(method, ...)
    empty = {}
    return k.invoke(id, method, ...)
  end

  -- Whether a queue has something, taking nothing; with nothing, the kernel listens to it.
  local function has(queue)
    if held[queue] ~= nil then
      return true
    elseif isquiet(queue) then
      return false
    elseif board.waitForInterrupt(0, {id, queue})[id] then
      return true
    end
    isempty(queue)
    return false
  end
  self.has = has

  -- A queue's next item: true and it; k.BLOCK with none yet; nil and the failure.
  function self.next(queue, n)
    local item = held[queue]
    if item ~= nil then
      held[queue] = nil
      return true, item
    elseif isquiet(queue) then
      return k.BLOCK
    end
    local ok, got, failure = k.read(id, queue, n)
    if not ok then
      return nil, failure
    elseif got == nil then
      isempty(queue)
      return k.BLOCK
    elseif queue == ACTIONS then
      self.started = true -- (it has said how its start went)
    elseif queue == EVENTS then
      self.room = true -- (whoever waits for this news asks again, though another took it)
    end
    return true, got
  end

  -- An item taken put back, to be given next; and the one waiting so.
  function self.keep(queue, item)
    held[queue] = item
  end
  function self.peek(queue)
    return held[queue]
  end

  -- Hears its events, keeping the last for whoever asks (a state: only its last matters, those before it
  -- counted in its lost). Whether one came (or its failure, which the next call on it says).
  local function news()
    if isquiet(EVENTS) then
      return false
    end
    local ok, event = k.read(id, EVENTS)
    if ok and event == nil then
      isempty(EVENTS)
      return false
    elseif ok then
      local before = held[EVENTS]
      if before then
        event.lost = (event.lost or 0) + (before.lost or 0) + 1
      end
      held[EVENTS] = event
    end
    return true
  end
  self.news = news

  -- Whether to ask it again for what it had none of (room for a write, a connection to accept): its events
  -- say when, or a call that may have changed it.
  function self.ready()
    self.room = self.room or news()
    return self.room
  end

  -- Whether it's open, as far as can be said without waiting: how its start went has come.
  local function isstarted()
    self.started = self.started or has(ACTIONS)
    return self.started
  end

  function self.read(n)
    if self.over == true then
      return ""
    end
    local ok, data = self.next(DATA, n)
    if ok == k.BLOCK then
      return k.BLOCK
    elseif not ok then
      self.over = data
      return nil, data
    elseif data == "" then
      self.over = true
    end
    return data
  end

  -- As much of 'data' as it has room for: how much; k.BLOCK with no room; nil and the failure.
  function self.write(data)
    if data == "" then
      return 0
    elseif not self.room then
      local opening = not self.started
      if not (opening and isstarted() or self.ready()) then
        return k.BLOCK
      end
    end
    repeat
      local ok, took, failure = self.invoke("write", data:sub(1, capacity))
      if not ok then
        self.room = true -- (a write wouldn't wait: it fails)
        return nil, failure
      elseif took > 0 then
        self.room = true
        return took
      end
      self.room = false
      local opening = not self.started
      local opened = opening and isstarted()
    until not (opened or news())
    return k.BLOCK
  end

  -- Poll's IN and OUT of its bytes.
  function self.readable()
    return self.over ~= nil or has(DATA)
  end
  function self.writable()
    if not isstarted() then
      return false
    end
    return self.ready()
  end

  function self.close()
    self.invoke("close") -- (closed already, or its device gone: nothing to do)
  end
  return self
end

function handle.file(id, started)
  local stream = handle.open(id, started)
  local queues = stream.queues
  local heard = queues -- the queues it's subscribed to
  local calls = {}
  function calls.next(name, n)
    if name ~= nil and heard[name] == nil then
      return dev.noqueue(name)
    elseif n ~= nil and (math.type(n) ~= "integer" or n < 1) or name == nil and stream.bytes and heard[DATA] ~= nil then
      return fail("EINVAL") -- (bytes have no seq: their queue must be named)
    elseif name == nil then -- (the first of any: each is seen, the earliest given)
      local first
      for queue in pairs(heard) do
        local ok, item = stream.next(queue)
        if ok == nil then
          return failed(item)
        elseif ok ~= k.BLOCK then
          stream.keep(queue, item)
          first = first and stream.peek(first).seq < item.seq and first or queue
        end
      end
      if not first then
        return k.BLOCK
      end
      name = first
    end
    local ok, item = stream.next(name, n)
    if ok == nil then
      return failed(item)
    end
    return ok == k.BLOCK and k.BLOCK or item
  end
  function calls.subscribe(...)
    local names = {}
    for i = 1, select("#", ...) do
      local name = select(i, ...)
      if type(name) ~= "string" or queues[name] == nil then
        return dev.noqueue(name)
      end
      names[name] = queues[name]
    end
    heard = next(names) and names or queues
    return true
  end

  -- Its method, by name. An action refused as its results are full waits till they're read, or with this file
  -- not subscribed to them they're dropped; accept, which the card answers at once, waits for a connection.
  local function call(self, op, ...)
    if op == "accept" and not stream.ready() then
      return k.BLOCK
    end
    while true do
      local answer = table.pack(stream.invoke(op, ...))
      if op ~= "accept" then
        stream.room = true -- (what waits for room, or a connection, is to ask again: it may have been closed)
      end
      local failure = answer[3]
      if answer[1] then
        if op == "accept" and answer[2] == nil then
          stream.room = false
          if not stream.ready() then
            return k.BLOCK
          end
        else
          return dev.answered(answer)
        end
      elseif answer[2] == "limit" and queues[failure.of] == true then
        if heard[failure.of] ~= nil then
          if self.nonblock then
            return fail("EBUSY", failure)
          end
          return k.BLOCK -- (this program's next on it is what ends this)
        end
        repeat
          local ok, item = k.read(id, failure.of)
        until not ok or item == nil
      else
        return dev.answered({nil, answer[2], nil, failure, n = 4})
      end
    end
  end
  return {
    type = "device",
    read = function(self, n)
      if not stream.bytes then
        return fail("EINVAL")
      end
      local data, failure = stream.read(n)
      if not data then
        return failed(failure)
      end
      return data
    end,
    write = function(self, data)
      if not stream.writes then
        return fail("EINVAL")
      end
      local took, failure = stream.write(data)
      if not took then
        return failed(failure)
      end
      return took
    end,
    ioctl = function(self, op, ...)
      if type(op) ~= "string" then
        return fail("ENOTTY")
      elseif calls[op] then
        return calls[op](...)
      end
      return call(self, op, ...)
    end,
    events = function(self, wanted)
      local names, why, errno = dev.polled(wanted, heard, heard)
      if not names then
        return nil, why, errno
      end
      local state = {}
      if wanted.PRI then
        state.PRI = false
        for name in pairs(names) do
          state.PRI = stream.has(name) or state.PRI
        end
      end
      if wanted.IN and stream.bytes then
        state.IN = stream.readable()
      end
      if wanted.OUT and stream.writes then
        state.OUT = stream.writable()
      end
      return state
    end,
    close = function(self)
      stream.close()
      return true
    end,
  }
end

return handle
