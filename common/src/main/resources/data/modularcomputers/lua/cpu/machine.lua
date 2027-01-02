-- machine.lua: the Lua CPU's firmware, between the host (the Java runner) and the EEPROM's code.
--
-- The host runs this as the firmware coroutine (firmware_co), on the computer's own thread, with the
-- standard library (debug included), and resumes it whenever it has an answer. This file builds the sandbox,
-- loads the EEPROM's text into it as the user coroutine (user_co), budgets user_co and freezes it
-- when its slice is spent, and serves its syscalls. The EEPROM's code is user code: it never sees
-- this file's locals, the real globals or the whole of 'debug'.
--
-- What it asks the host, by yielding firmware_co:
--   "slice"                       the slice is spent: a point where the host may save the machine;
--                                 resumed at once
--   "call", name, args...         a board call (list, status, type, methods, doc, info, uptime,
--                                 time, setLabel, power, getPowerSensitivity, setPowerSensitivity, lastShutdown,
--                                 hardware, invoke, queues, read; board.uptime asks
--                                 "clock" instead, the same clock answered at once), carried out on the server thread, where
--                                 devices live; answered with its values
--   "baseline"                    the sandbox is built: the host measures the memory held as the
--                                 baseline the program's RAM goes on top of; asked once
--   "clock"                       the machine's clock (uptime), in ticks; answered at once
--   "wait", deadline, held, sources
--                                 wait until one of the sources ({id, queue...} each) has something in
--                                 a queue, or isn't there (deadline: on the
--                                 machine's clock, -1 for none, so a wait saved partway ends when
--                                 it would have; held: how many of each queue the inbox and the rings
--                                 hold, by id then queue); answered with those that ended it
--                                 ({index, queues, missing} each), the device data taken
--                                 for the inbox ({id, queue, value} each), and what's wrong with a
--                                 source, if anything ({index, queue}: a queue its device hasn't got)
--   "poweroff", "reboot"          the machine turns off, or off and on again; never resumed
-- and what it ends with: "returned" (the EEPROM's code returned: a panic), "abort", why (the
-- EEPROM's text didn't load), or an error (the EEPROM's code crashed).
--
-- Queues (the user's, 2026-12-30): what a device gives a program waits in its queues, by name
-- (actions, events, data...), each lossless or lossy; board.read(id, queue) takes the next item, and
-- board.waitForInterrupt(seconds, id or {id, queue...}, ...) waits for one. An id is a device's (or its
-- slot's path), "bus", "power", "console" or a handle.
--
-- Rings (user design, 2026-10-14): a program may give this file a ring for a queue
-- (board.ring(id, queue, size)): a table it reads, {head, tail, size, [1..size] = packets}, which
-- this file fills with what the device sends, without being asked, as a device writes into a ring
-- its driver gave it by DMA. The host takes a device's data as it arrives, up to the room each
-- ring has (its credit: this file reports the free slots at every resume), into a mailbox; at every
-- resume of user code, this file moves the mailbox into the rings. The program reads packets
-- between head and tail and moves head on; this file only ever writes slots and tail. A queue
-- with a ring isn't cached in the inbox.
--
-- Stops (user design, 2026-10-15; LungoLua 1.1's thaw with stops): a program may name coroutines
-- (board.addstop) whose resumer should hear of new input at once, as a scheduler names its
-- children. When a ring gets data the program had nothing left of (it had taken all before), this
-- file thaws user code with those stops: the resume of a named coroutine returns as if it had just
-- frozen there (debug.isfrozen is then true; the program thaws it to go on, with the sandbox's
-- debug.thaw), so the scheduler runs, sees the data in its ring, and decides. Otherwise a thaw is
-- plain. Nothing in user code has to ask for input.
--
-- Traps and the timer (2026-10-15): board.trap() is the CPU's syscall instruction: it freezes user
-- code where it is and thaws it with the stops, so the resume of the nearest named coroutine returns
-- (its scheduler, a kernel, serves the request the coroutine left and thaws it); with no stop in the
-- chain it returns at once. It's answered here, with no host call, and the slice goes on with what
-- it had left. A spent slice is the timer interrupt: its thaw stops too, so a kernel gets control
-- back from a busy process at least once a slice, as a timer tick preempts a real one. One spent while
-- the kernel itself runs stops nothing: board.expired() says so, as a real timer's interrupt, masked in
-- the kernel, is still pending as a syscall ends: whether a slice ran out since it was last asked.
--
-- Device data (user design, 2026-10-13): this file caches what devices have (keys, sensor events)
-- in its inbox, by id and queue. As a wait is answered the host takes, from each queue with
-- data, as much as the inbox has room for of it (its size comes from the RAM: none with only
-- tier 1); a device keeps the rest, so nothing is dropped here, and a full one never crowds out
-- another. A read of a queue comes from the
-- inbox with no syscall, and a wait the inbox can answer needs none either. What's here is counted
-- by board.queues as prefetched.
--
-- Syscalls freeze instead of yielding, and are served here (user design, 2026-12-29: a real syscall):
-- the program's board functions are the host's (LuaRunner's boardCall). One only leaves its request
-- in the registry and spends what's left of the slice, so the budget callback freezes user_co's
-- whole chain, wherever it is (inside coroutines, a sort's comparison, a gsub callback), and the
-- freeze lands here. This file does the work on firmware_co, puts the reply in the request, and thaws;
-- the host's function returns it. No user coroutine sees a yield, and pcall can't catch a freeze.
-- None of this file's work runs on the program's coroutines, where its debug hooks and finalizers
-- do: so the program may have debug.sethook, and nothing it sets stops a call partway. (The one call
-- answered with no freeze, a board.read the inbox holds, is answered inside the host's function.)
--
-- This file never calls methods on strings ("s:sub()"): the string metatable is shared with user
-- code.

-- The EEPROM's text, taken from the registry, where the host put it: dropped once it's compiled, as
-- is the bootloader's function once user code has it (a chunk's arguments, or this chunk's locals,
-- would keep both for as long as the machine runs).
local image = debug.getregistry()["modularcomputers.image"]
debug.getregistry()["modularcomputers.image"] = nil

local coroutine_create, coroutine_resume, coroutine_status, coroutine_yield =
  coroutine.create, coroutine.resume, coroutine.status, coroutine.yield
local setbudget, freeze, thaw, isfrozen = debug.setbudget, debug.freeze, debug.thaw, debug.isfrozen
-- The host's switch: while user code runs it may use the RAM less the firmware's reserve, so a
-- program that fills its memory gets Lua's error and this file can still answer the host.
local usermode = debug.getregistry()["modularcomputers.usermode"]
-- The board's interrupt status, as the server thread published it the moment a line rose: which
-- queues of a wait's sources have something in their devices still. Read here, free.
local pending = debug.getregistry()["modularcomputers.pending"]
-- The host's mailbox of pushed device data (id, queue, value, id, queue, value...), nil when empty;
-- and its ear for how much room each ring has.
local drain = debug.getregistry()["modularcomputers.drain"]
local credit = debug.getregistry()["modularcomputers.credit"]
local load, pairs, ipairs, select, type, error, tostring, rawlen = load, pairs, ipairs, select, type, error, tostring, rawlen
local table_pack, table_unpack, table_remove = table.pack, table.unpack, table.remove
local setmetatable, rawget, rawset, pcall = setmetatable, rawget, rawset, pcall
local math_huge, math_floor, math_type = math.huge, math.floor, math.type
local table_create = table.create

-- Steps user_co runs before its budget freezes it: how often the host gets a safe point.
local SLICE = 100000
-- The most packets a ring may hold.
local RING_MAX = 1024
-- The most queue names a source of a wait may have (no device has as many): they're copied here, on
-- the firmware's reserve.
local WAIT_QUEUES_MAX = 16
-- The longest a name (an id, a queue) may be, in bytes: the host keeps those a program uses.
local NAME_MAX = 256

local user_co
-- The inbox: a few items of each queue, by id then queue: {[1] = oldest, ...}.
-- In the registry too, for the host's side of read, which answers from it.
local inbox = {}
local registry = debug.getregistry()
registry["modularcomputers.inbox"] = inbox
registry["modularcomputers.spent"] = false
registry["modularcomputers.request"] = false

-- The rings the program gave, by id then queue: {ring = its table, size, tail (this file's own count; the
-- ring's tail field is a copy for the program), overflow = what came and had no slot yet, armed =
-- the program had taken everything: new data is news, and stops the thaw}.
local rings = {}

-- The coroutines whose resumer hears of new input (board.addstop): weak, so a stop that's
-- dropped by the program goes with it.
local stops = setmetatable({}, {__mode = "k"})

-- A ring's head as the program left it, trusted only within [tail - size, tail]: anything else
-- reads as full, so this file never writes past the slots it made.
local function head_of(r)
  local head = rawget(r.ring, "head")
  if math_type(head) ~= "integer" or head > r.tail or head < r.tail - r.size then
    return r.tail - r.size
  end
  return head
end

-- Puts a packet in a ring's next slot, if it's free: no allocation (the slot and the fields exist).
local function store(r, value)
  if r.tail - head_of(r) >= r.size then
    return false
  end
  rawset(r.ring, r.tail % r.size + 1, value)
  r.tail = r.tail + 1
  rawset(r.ring, "tail", r.tail)
  return true
end

-- A queue's entry in the inbox or the rings (by id then queue), or nil.
local function of(all, id, queue)
  local queues = all[id]
  return queues and queues[queue]
end

local function put(all, id, queue, entry)
  local queues = all[id]
  if not queues then
    queues = {}
    all[id] = queues
  end
  queues[queue] = entry
end

-- Items waiting for the program in a queue's ring, or in its inbox.
local function unread(id, queue)
  local r = of(rings, id, queue)
  if r then
    return r.tail - head_of(r) + #r.overflow
  end
  local items = of(inbox, id, queue)
  return items and #items or 0
end

-- Every queue the inbox or a ring holds something of: f(id, queue, count).
local function each_held(f)
  for id, queues in pairs(inbox) do
    for queue, items in pairs(queues) do
      if #items > 0 and not of(rings, id, queue) then
        f(id, queue, #items)
      end
    end
  end
  for id, queues in pairs(rings) do
    for queue in pairs(queues) do
      local count = unread(id, queue)
      if count > 0 then
        f(id, queue, count)
      end
    end
  end
end

-- How much of a queue is here already, unread: items, or bytes when they're bytes.
local function prefetched(id, queue)
  local total = 0
  local function count(item)
    total = total + (type(item) == "string" and #item or 1)
  end
  local r = of(rings, id, queue)
  if r then
    for i = head_of(r), r.tail - 1 do
      count(rawget(r.ring, i % r.size + 1))
    end
    for _, item in ipairs(r.overflow) do
      count(item)
    end
    return total
  end
  for _, item in ipairs(of(inbox, id, queue) or {}) do
    count(item)
  end
  return total
end

-- Puts an item that's out of its device where the program reads it: its queue's ring when it has one
-- (at the next delivery, before user code runs), else its inbox.
local function keep(id, queue, item)
  local r = of(rings, id, queue)
  if r then
    r.overflow[#r.overflow + 1] = item
    return
  end
  local items = of(inbox, id, queue)
  if not items then
    items = {}
    put(inbox, id, queue, items)
  end
  items[#items + 1] = item
end

-- What the host pushed (and what a save held of it), each to its queue's ring, in the order it came.
local function gather()
  local got = drain()
  if got then
    for i = 1, #got, 3 do
      keep(got[i], got[i + 1], got[i + 2])
    end
  end
end

-- Before user code resumes (firmware mode): what the host pushed goes into the rings, and the host
-- hears how much room each has now. Whether a ring got news: data where the program had taken
-- everything (so a stop isn't repeated until it has taken what came before).
local function deliver()
  gather()
  local news = false
  for id, queues in pairs(rings) do
    for queue, r in pairs(queues) do
      if head_of(r) == r.tail and r.overflow[1] == nil then
        r.armed = true -- all taken: the next data is news
      end
      local before = r.tail
      while r.overflow[1] ~= nil and store(r, r.overflow[1]) do
        table_remove(r.overflow, 1)
      end
      if r.tail > before and r.armed then
        r.armed = false
        news = true
      end
      credit(id, queue, r.size - (r.tail - head_of(r)) - #r.overflow)
    end
  end
  return news
end

-- A thaw that stops at the program's stops (the resume of a named coroutine returns).
local function thaw_stopping(co)
  return thaw(co, stops)
end

-- Asks the host (yields firmware_co).
local ask = coroutine_yield

-- The budget's callback always freezes: where a freeze can't happen, the engine ends user_co's
-- chain with an error instead, and the CPU shows it. Nothing runs on unfrozen past its slice.
local function spent(co)
  usermode(false) -- the firmware's now: the freeze may need its reserve (user mode comes back with the thaw)
  freeze(user_co)
end

-- Asks the host for a call or a wait: a safe point, where it may save the machine (so a new slice
-- begins: see the end of this file).
local safe = false
local function call(...)
  safe = true
  return ask(...)
end

-- An argument the program got wrong: its error says the program's line (the host's side adds it).
local function bad(n, name, expected)
  error({argument = "bad argument #" .. n .. " to '" .. name .. "' (" .. expected .. ")"}, 0)
end

-- An id a program names a device by: its name, or a handle a device gave.
local function check_id(n, name, id)
  if type(id) ~= "string" and type(id) ~= "userdata" then
    bad(n, name, "a device's id or a handle expected, got " .. type(id))
  elseif type(id) == "string" and #id > NAME_MAX then
    bad(n, name, "an id of at most " .. NAME_MAX .. " bytes expected")
  end
end

local function check_queue(n, name, queue)
  if type(queue) ~= "string" then
    bad(n, name, "a queue's name expected, got " .. type(queue))
  elseif #queue > NAME_MAX then
    bad(n, name, "a queue's name of at most " .. NAME_MAX .. " bytes expected")
  end
end

-- What a wait was given, checked: {id, queue...} each. The program's tables are read raw: none of
-- its metamethods may run here.
local function sources_of(...)
  local sources = {}
  for i = 1, select("#", ...) do
    local given = select(i, ...)
    if type(given) ~= "table" then
      check_id(i + 1, "waitForInterrupt", given)
      sources[i] = {given}
    else
      local id, count = rawget(given, 1), rawlen(given)
      check_id(i + 1, "waitForInterrupt", id)
      if count < 2 then
        bad(i + 1, "waitForInterrupt", "a queue's name expected after its id, got none")
      elseif count > WAIT_QUEUES_MAX + 1 then
        bad(i + 1, "waitForInterrupt", "at most " .. WAIT_QUEUES_MAX .. " queues' names expected")
      end
      local source = {id}
      for q = 2, count do
        local queue = rawget(given, q)
        check_queue(i + 1, "waitForInterrupt", queue)
        source[q] = queue
      end
      sources[i] = source
    end
  end
  return sources
end

-- Whether a wait's source asked for a queue: one of those it names, or any when it names none.
local function wants(source, queue)
  if #source == 1 then
    return true
  end
  for i = 2, #source do
    if source[i] == queue then
      return true
    end
  end
  return false
end

-- Adds a queue to what a wait answers, by its source's id as the program gave it.
local function wake(woke, id, queue)
  local queues = woke[id]
  if not queues then
    queues = {}
    woke[id] = queues
  end
  if queue then
    for _, already in ipairs(queues) do
      if already == queue then
        return
      end
    end
    queues[#queues + 1] = queue
  end
end

local function copy(t)
  local c = {}
  for k, v in pairs(t) do
    c[k] = v
  end
  return c
end

-- The sandbox: what the EEPROM's code sees as its globals.
local sandbox = {
  assert = assert, error = error, getmetatable = getmetatable, ipairs = ipairs, next = next,
  pairs = pairs, pcall = pcall, rawequal = rawequal, rawget = rawget, rawlen = rawlen,
  rawset = rawset, select = select, setmetatable = setmetatable, tonumber = tonumber,
  tostring = tostring, type = type, xpcall = xpcall, _VERSION = _VERSION,
  coroutine = copy(coroutine), string = copy(string), table = copy(table), math = copy(math),
  utf8 = copy(utf8),
}
sandbox._G = sandbox

-- Text only (crafted bytecode is the classic way out of a VM), and the sandbox by default.
sandbox.load = function(chunk, name, mode, env)
  return load(chunk, name, "t", env or sandbox)
end

-- The collector is the VM's: a program may measure it and nudge it, not stop it.
local collect = collectgarbage
-- A program's own frozen coroutines (a stop left one so): whether one is, and going on with it; and
-- a traceback, for reporting errors (LungoLua's reads the stack raw: no metamethod of the program's runs).
sandbox.debug = {
  traceback = debug.traceback,
  isfrozen = function(co)
    return isfrozen(co)
  end,
  thaw = function(co)
    return thaw(co)
  end,
  -- hooks see no firmware: its work is on another coroutine, and a board call is a host function
  sethook = debug.sethook,
  gethook = debug.gethook,
}

sandbox.collectgarbage = function(what, ...)
  what = what or "collect"
  if what == "count" or what == "step" or what == "collect" or what == "isrunning" then
    return collect(what, ...)
  end
  error("collectgarbage: '" .. tostring(what) .. "' isn't allowed", 2)
end

-- A ring's table, empty.
local function new_ring(size)
  local ring = table_create(size, 3)
  for i = 1, size do
    ring[i] = false
  end
  ring.head, ring.tail, ring.size = 0, 0, size
  return ring
end

-- The board's calls, as this file serves them, on firmware_co, by the name the program calls: each
-- returns its answer, or raises what the program's call raises. They run with no budget, so none may
-- do with an argument what could call a program's metamethod (index, compare, concatenate or call a
-- table before its type is known): its code would run past every slice.
local serve = {
  list = function() return call("call", "list") end,
  status = function() return call("call", "status") end,
  type = function(address) return call("call", "type", address) end,
  methods = function(address) return call("call", "methods", address) end,
  doc = function(address, method) return call("call", "doc", address, method) end,
  info = function(address) return call("call", "info", address) end,
  uptime = function() return ask("clock") end, -- (the machine's clock: answered at once, no server hop)
  time = function() return call("call", "time") end,
  setLabel = function(address, label) return call("call", "setLabel", address, label) end,
  power = function() return call("call", "power") end,
  -- how far apart, in percent, the marks are at which a battery's charge is an event of "power"'s; set: true, or false and why
  getPowerSensitivity = function() return call("call", "getPowerSensitivity") end,
  setPowerSensitivity = function(percent) return call("call", "setPowerSensitivity", percent) end,
  -- why it last stopped, as its board recorded it: {cause, message, time} (an abort's cause and what it said)
  lastShutdown = function() return call("call", "lastShutdown") end,
  hardware = function() return call("call", "hardware") end,
  -- true and the method's values, or false and why it failed (a device never stops the machine)
  invoke = function(target, method, ...)
    return call("call", "invoke", target, method, ...)
  end,
  -- an id's queues, by name: {lossless, capacity, used, prefetched, doc}; nil when it isn't there
  queues = function(id)
    check_id(1, "queues", id)
    local queues = call("call", "queues", id)
    if queues then
      gather()
      for name, queue in pairs(queues) do
        queue.prefetched = prefetched(id, name)
      end
    end
    return queues
  end,
  -- true and a queue's next item (nil: none now), or false and why; bytes: at most n of them.
  -- One the inbox can answer never comes here: the host's side answers it.
  read = function(id, queue, n)
    check_id(1, "read", id)
    check_queue(2, "read", queue)
    if n ~= nil and (math_type(n) ~= "integer" or n < 1) then
      bad(3, "read", "a positive integer expected")
    end
    local ok, item = call("call", "read", id, queue, n)
    if ok and item == nil and type(id) == "string" and not of(rings, id, queue) and not of(inbox, id, queue) then
      put(inbox, id, queue, {}) -- (nothing yet: the next reads are answered here, free, till its interrupt says there's something)
    end
    return ok, item
  end,
  -- waits until one of the sources (an id, for any of its queues, or {id, queue...}) has something
  -- to read or isn't there, or 'seconds' pass (nil: for ever); returns those, by id: an array of the
  -- queues ready, its missing true when it isn't there. With no sources, it sleeps.
  waitForInterrupt = function(seconds, ...)
    if seconds ~= nil and type(seconds) ~= "number" then
      bad(1, "waitForInterrupt", "number expected, got " .. type(seconds))
    end
    local sources = sources_of(...)
    local woke = {}
    -- A warm inbox answers at once, here: no server call. But news goes cold: a queue waited on
    -- with something in its device and nothing of it here (a key just typed), or an id that isn't there, goes
    -- to the server thread, which answers with everything ready and tops every queue here up.
    local raised = #sources > 0 and pending(sources) -- (nil: only the server can say)
    if raised then
      local news = false
      for i = 1, #raised, 2 do
        local source, queue = sources[raised[i]], raised[i + 1]
        if queue == "" or (unread(source[1], queue) == 0 and wants(source, queue)) then
          news = true
          break
        end
      end
      if not news then
        local warm = false
        each_held(function(id, queue)
          for _, source in ipairs(sources) do
            if source[1] == id and wants(source, queue) then
              wake(woke, id, queue)
              warm = true
            end
          end
        end)
        if warm then
          return woke
        end
      end
    end
    local ticks = (seconds == nil or seconds == math_huge) and -1 or math_floor(seconds * 20.0 + 0.5) -- (a float's: a huge integer would wrap round)
    if seconds ~= nil and not (seconds >= 0) then
      ticks = 0 -- (NaN too)
    elseif math_type(ticks) ~= "integer" then
      ticks = -1 -- (longer than the clock counts: for ever)
    end
    -- The host counts what's here as ready, and tops each queue up as it answers.
    local held = {}
    each_held(function(id, queue, count)
      put(held, id, queue, count)
    end)
    -- (its length becomes a deadline)
    local ready, items, unknown = call("wait", ticks < 0 and ticks or ask("clock") + ticks, held, sources)
    -- The data's out of the devices now, so it must reach the program: a queue's ring when it has one
    -- (the host may not know it does: after a restore it learns
    -- the rings again only at the next delivery, and a wait saved partway is answered first), its
    -- inbox otherwise. What was pushed before (a save's, then) came first, so it goes first.
    gather()
    for _, item in ipairs(items) do
      keep(item.id, item.queue, item.value)
    end
    if unknown then
      bad(unknown.index + 1, "waitForInterrupt", "no queue '" .. unknown.queue .. "' on it")
    end
    for _, one in ipairs(ready) do
      local id = sources[one.index][1]
      wake(woke, id)
      for _, queue in ipairs(one.queues) do
        wake(woke, id, queue)
      end
      if one.missing then
        woke[id].missing = true
      end
    end
    return woke
  end,
  -- gives this file a ring for a queue, 'size' packets: it fills the ring as the device
  -- sends, with no call (see "Rings" above); returns the ring, {head, tail, size, [1..size]}
  ring = function(id, queue, size)
    if type(id) ~= "string" then
      bad(1, "ring", "a device's id expected, got " .. type(id))
    end
    check_id(1, "ring", id)
    check_queue(2, "ring", queue)
    if math_type(size) ~= "integer" or size < 1 or size > RING_MAX then
      bad(3, "ring", "an integer from 1 to " .. RING_MAX .. " expected")
    end
    local has = call("call", "queues", id)
    if has and not has[queue] then
      bad(2, "ring", "no queue '" .. queue .. "' on it") -- (nothing would ever fill it; a device not there yet may come)
    end
    usermode(true) -- the program's memory, so not on the reserve: without room, the error is its own
    local made, ring = pcall(new_ring, size)
    usermode(false)
    if not made then
      error(ring, 0)
    end
    gather()
    -- what an earlier ring or the inbox holds of the queue goes to this one first: the program reads it there now
    local overflow = {}
    local before = of(rings, id, queue)
    if before then
      for i = head_of(before), before.tail - 1 do
        overflow[#overflow + 1] = rawget(before.ring, i % before.size + 1)
      end
      for _, item in ipairs(before.overflow) do
        overflow[#overflow + 1] = item
      end
    end
    for _, item in ipairs(of(inbox, id, queue) or {}) do
      overflow[#overflow + 1] = item
    end
    if inbox[id] then
      inbox[id][queue] = nil
    end
    put(rings, id, queue, {ring = ring, size = size, tail = 0, overflow = overflow, armed = true})
    credit(id, queue, size - #overflow) -- (it goes in at the next delivery)
    return ring
  end,
  -- names a coroutine whose resumer hears of new input at once (see "Stops" above); removestop
  -- takes it back
  addstop = function(co)
    if type(co) ~= "thread" then
      bad(1, "addstop", "coroutine expected, got " .. type(co))
    end
    stops[co] = true
  end,
  removestop = function(co)
    if type(co) ~= "thread" then
      bad(1, "removestop", "coroutine expected, got " .. type(co))
    end
    stops[co] = nil
  end,
  -- the syscall instruction: stops at the nearest stop, whose resumer serves what it was left
  -- (see "Traps and the timer" above); returns when thawed, or at once with no stop in the chain
  trap = function() end,
  -- the machine turns off (ACPI soft-off), as its power button does. It never returns.
  poweroff = function() ask("poweroff") end,
  -- the machine turns off and on again: the EEPROM boots afresh. It never returns.
  reboot = function() ask("reboot") end,
}
-- What the program calls: the host's functions, one for each served here.
sandbox.board = copy(registry["modularcomputers.calls"])
for name in pairs(sandbox.board) do
  if not serve[name] then
    error("the firmware doesn't serve board." .. name)
  end
end

-- (answered by the host's function alone, with no freeze: see "Traps and the timer")
sandbox.board.expired = registry["modularcomputers.expired"]

-- The sandbox is built: the host measures what's held now as the baseline the program's RAM goes
-- on top of (so the RAM is all the program's, whatever this file and the libraries take).
ask("baseline")

local main, why = load(image, "=eeprom", "t", sandbox)
image = nil
if not main then
  return "abort", "EEPROM: " .. why
end
user_co = coroutine_create(main)
main = nil
setbudget(user_co, SLICE, spent)

-- Runs user code (a resume or a thaw) in user mode; its results are packed back in the firmware's.
local function user(run)
  usermode(true)
  local a, b, c = run(user_co)
  usermode(false)
  return a, b, c
end

-- Serves the request a board call left: its reply is pcall's, {true, values...}, or {false, the
-- error, whether it's about the arguments}.
local function answer(request)
  local reply = table_pack(pcall(serve[request[1]], table_unpack(request, 2, request.n)))
  if not reply[1] and type(reply[2]) == "table" then
    reply = {false, reply[2].argument, true}
  end
  request.reply = reply
end

local result = table_pack(user(coroutine_resume))
while true do
  if isfrozen(user_co) then
    local stop = false -- a trap or the timer: the thaw stops
    local budget
    local request = registry["modularcomputers.request"]
    safe = false
    if request then
      registry["modularcomputers.request"] = false
      stop = request[1] == "trap"
      budget = request.left
      answer(request)
      request = nil
    else
      budget = 0
    end
    -- A new slice begins only at a safe point (the host asked for a call, a wait or a slice): a call
    -- answered without one goes on with what its slice had left, or a program making only those
    -- would never come to one, and a save would wait for ever.
    if safe then
      budget = SLICE
    elseif budget <= 0 then
      ask("slice") -- the slice is spent: the timer
      registry["modularcomputers.spent"] = true
      stop = true
      budget = SLICE
    end
    setbudget(user_co, budget, spent)
    if deliver() or stop then
      result = table_pack(user(thaw_stopping)) -- new input: the program's scheduler hears at once
    else
      result = table_pack(user(thaw))
    end
  elseif coroutine_status(user_co) == "dead" then
    if result[1] then
      return "returned"
    end
    error(result[2], 0)
  else
    ask("slice") -- the EEPROM's code yielded at its top: it gives up its turn
    setbudget(user_co, SLICE, spent)
    deliver()
    result = table_pack(user(coroutine_resume))
  end
end
