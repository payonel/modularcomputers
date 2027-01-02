-- devfs: /dev, devices as files, as Linux's devtmpfs. The kernel's own: console (its console tty),
-- tty (the opening process's own terminal), null and zero; and every device on the bus, by the
-- kernel's name for it (eeprom, storage0, internet0). A device's file is read and written (read(2),
-- write(2)) only where the device has bytes: a raw disk's (a block device's: by byte offset; one with a
-- filesystem, hfs, refuses them: EMEDIUMTYPE), a terminal's, the EEPROM's image (written whole, at
-- close), a sound card's samples (OSS's dsp); any other's reads and writes are EINVAL, as Linux's are on
-- a device with none. A device's state as text is in /sys.
--
-- What a device does is its file's ioctls: its methods, by name (its own API, as a Linux device's
-- ioctls are), tables in and out; an action given while it can't be taken waits its turn. And two of
-- the kernel's own, for a device with queues: next([queue[, n]]), its next item, waiting for one, and
-- subscribe([queue, ...]), which queues the file is given (see "queues"). On a file set O_NONBLOCK none of them
-- waits. It's ready for poll (PRI) while a queue it's subscribed to has something.
--
-- An open file holds the device's id: it reaches that device or fails (ENODEV, and the kernel reads the
-- bus again), whatever happens to the names meanwhile. The names come from the kernel's view of the bus
-- (k.devices), which may be a moment behind: no lookup here makes a board call.
local k, vfs = ...

local fail = vfs.fail

local fs = {type = "devfs"}

local TENTH = 2 -- a tenth of a second, in ticks (VTIME's unit; 20 ticks a second)

-- A raw read's wait, POSIX's MIN and TIME: VMIN 0 and VTIME 0, what's there now; VMIN 0, the first
-- byte, or VTIME tenths of a second pass ("": none); VTIME 0, VMIN bytes (or all of n); else the
-- first byte, then VMIN bytes, or VTIME after the last came. Its answer, or k.BLOCK ('request'
-- keeps its timer; the process wakes at its deadline). One that mustn't wait ('now') takes what's there.
local function rawread(t, n, p, request, now)
  local min, time = t.flags.vmin, t.flags.vtime
  local have = t:pending()
  local want = math.min(min, n)
  if have > 0 and (have >= want or now) or min == 0 and time == 0 then
    return t:read(n) or ""
  elseif time == 0 or have == 0 and min > 0 then
    return k.BLOCK
  end
  local at = k.now()
  if min > 0 and have ~= request.seen then
    request.seen, request.deadline = have, at + time * TENTH -- (the timer starts again at each byte)
  end
  request.deadline = request.deadline or at + time * TENTH
  if at >= request.deadline then
    return t:read(n) or ""
  end
  p.wakeat = request.deadline
  return k.BLOCK
end

-- A tty as a file: reads block until a line (or what's typed, in raw mode, as VMIN and VTIME say)
-- is ready. (A hung-up tty, a pty whose master closed, reads as its end and fails writes, as Linux's.)
function k.ttyfile(t)
  if t.opened then
    t:opened() -- (a pty counts its terminal end's open files)
  end
  return {
    type = "tty",
    tty = t,
    events = function(self)
      -- (OUT only while a write wouldn't wait: a pty's master holding all it holds, it would)
      return {IN = #t.ready > 0 or t.hungup, OUT = not t.hungup and not (t.full and t:full()), HUP = t.hungup}
    end,
    read = function(self, n, p, request)
      if t.hungup then
        return ""
      elseif not t.flags.icanon and p then
        return rawread(t, n, p, request, self.nonblock)
      end
      local data = t:read(n)
      if data == nil then
        return k.BLOCK
      end
      return data
    end,
    write = function(self, data)
      if t.hungup then
        return fail("EIO")
      elseif t:write(data) == k.BLOCK then
        return k.BLOCK -- (a pty's master is full)
      end
      return #data
    end,
    close = t.closed and function()
      t:closed()
      return true
    end,
  }
end

-- null and zero: writes are taken and dropped; reads give 'read's answer.
local function discard(self, data)
  return #data
end

local function sink(read)
  return function()
    return {type = "device", read = read, write = discard}
  end
end

local devices = {
  console = function()
    return k.ttyfile(k.console)
  end,
  tty = function(process)
    if not (process and process.tty) then
      return fail("ENODEV")
    end
    return k.ttyfile(process.tty)
  end,
  null = sink(function()
    return ""
  end),
  zero = sink(function(self, n)
    return ("\0"):rep(n)
  end),
}

-- The types of the devices that have bytes: a disk (a block device's file), a sound card (OSS's /dev/dsp),
-- the EEPROM (its image) and a terminal.
local DISK, SOUND, EEPROM, TERMINAL = "storage", "sound", "eeprom", "terminal"
local BYTES = "data" -- a terminal's queue of the bytes typed
local NOT_FOUND = "not_found" -- the board's why for what isn't there (a method a device hasn't)

-- What a path in /dev names: one of the kernel's devices (its maker), or a bus device (every one
-- has a file).
local function find(path)
  local name = path:match("^/([^/]+)$") or ""
  return devices[name], k.devices.byname[name]
end

-- A device's failure as an errno: a fault (the machine's own: a part missing, an I/O or internal error)
-- is EIO, whatever was asked, as a Linux driver's; anything else, 'errno'.
local function errnoof(failure, errno)
  return type(failure) == "table" and failure.why == "fault" and "EIO" or errno
end

-- A device call's failure, as a file's: a device that's gone (not_found, a device: k.invoke has read
-- the bus again, the kernel's view was out of date) is ENODEV; a fault, EIO; anything else, 'errno'
-- (EIO unless said).
local function failed(why, errno, failure)
  if type(failure) == "table" and failure.why == "not_found" and failure.kind == "device" then
    return fail("ENODEV")
  end
  return fail(errnoof(failure, errno or "EIO"))
end

-- ---- queues -------------------------------------------------------------------------------------

-- What a device gives waits in its queues (board.queues), each lossless or not, and that's all the
-- kernel goes by, never a queue's name (the user's, 2026-12-30). Every file open for reading on a
-- device is a reader: it has a pipe a queue, and every item taken from the device goes into all of
-- its readers' pipes (a script and a cat each see everything). An item is taken when a reader asks
-- and its own pipe is empty, so what nobody asks for waits in the device. A pipe is bounded,
-- FILE_ITEMS; one that's full:
--   lossless: the kernel takes no more of that queue till its reader reads or closes, so the others
--     wait, and once the device's own queue is full too, so does the next action, whoever gives it
--     (as tee waits for its slowest reader). Nothing is ever thrown away.
--   lossy: that pipe's oldest goes, and the next item read from it says how many did (lost: one
--     number, with those the device lost).
-- With no readers a lossless queue's items are taken and dropped as the next action's given; a lossy
-- one's stay in the device, which drops its own oldest. A file open only to write is no reader. A
-- file reads from its open on, never what waited before (evdev's way): its pipe skips it.
local FILE_ITEMS = 32
local readers = {} -- by device id: {[reader] = true}; a reader: {id, pipes = {[queue] = its items, oldest first, lossless, skip, lost, old}}
local taken = {} -- by device id: counts what empties its queues: each item the kernel takes, and its leaving the bus

local function deepcopy(value)
  if type(value) ~= "table" then
    return value
  end
  local c = {}
  for key, v in pairs(value) do
    c[key] = deepcopy(v)
  end
  return c
end

-- An item (or bytes) into a reader's pipe, but for what waited in the device before it began
-- (skip: how many, those the device lost since among them).
local function put(pipe, item)
  if type(item) == "string" then
    local before = math.min(pipe.skip, #item)
    pipe.skip = pipe.skip - before
    if before == #item then
      return
    end
    pipe[#pipe + 1] = item:sub(before + 1)
  else
    local lost = item.lost or 0
    local before = math.min(pipe.skip, lost)
    pipe.skip, lost = pipe.skip - before, lost - before
    if pipe.skip > 0 then
      pipe.skip = pipe.skip - 1
      return
    end
    item = deepcopy(item)
    item.lost = lost > 0 and lost or nil
    pipe[#pipe + 1] = item
  end
  if not pipe.lossless and #pipe > FILE_ITEMS then
    local gone = table.remove(pipe, 1)
    pipe.old = math.max(0, pipe.old - 1)
    pipe.lost = pipe.lost + (type(gone) == "table" and 1 + (gone.lost or 0) or 0)
  end
end

-- A pipe's oldest item, taken (bytes: all of them, at most n).
local function pop(pipe, n)
  if type(pipe[1]) == "string" then
    local bytes = table.concat(pipe)
    for i = #pipe, 1, -1 do
      pipe[i] = nil
    end
    if n and n < #bytes then
      pipe[1], bytes = bytes:sub(n + 1), bytes:sub(1, n)
    end
    return bytes
  end
  local item = table.remove(pipe, 1)
  pipe.old = math.max(0, pipe.old - 1)
  if pipe.lost > 0 then
    item.lost, pipe.lost = (item.lost or 0) + pipe.lost, 0
  end
  return item
end

-- Whether a reader's full pipe holds a device's queue up: a lossless one's (a lossy one's oldest goes).
local function full(id, name)
  for reader in pairs(readers[id] or {}) do
    local pipe = reader.pipes[name]
    if pipe and pipe.lossless and #pipe >= FILE_ITEMS then
      return true
    end
  end
  return false
end

-- Takes a queue's next item from its device, into every reader's pipe: true and it; false when it has
-- none; nil, why and the failure when it can't be read.
local function fetch(id, name)
  local ok, item, failure = k.read(id, name)
  if not ok then
    return nil, item, failure
  elseif item == nil then
    return false
  end
  taken[id] = (taken[id] or 0) + 1
  k.delivered = true -- (maybe into other files' pipes: their waiters have news, a pass of their own)
  for reader in pairs(readers[id] or {}) do
    local pipe = reader.pipes[name]
    if pipe then
      put(pipe, item)
    end
  end
  return true, item
end

-- Takes all a queue has from its device: into its readers' pipes while they have room (dropped, when
-- it has no readers). How many it took, and whether its device's is empty now: its interrupt is down.
local function drain(id, name)
  local count = 0
  while not full(id, name) do
    if not fetch(id, name) then
      return count, true
    end
    count = count + 1
  end
  return count, false
end

-- Whether a reader's pipe has something, taking from the device until it does: true; false when
-- nothing's come (the kernel listens for it) or another reader's full pipe holds the queue up (that
-- one's read, or its close, is the kernel's progress: this is asked again); nil, why and the failure
-- (its device gone: nothing more comes, whoever's pipe is full).
local function ask(reader, name)
  local id, pipe = reader.id, reader.pipes[name]
  while pipe[1] == nil do
    if pipe.lossless and full(id, name) then
      if not k.devices.byid[id] then
        return nil, NOT_FOUND, {why = NOT_FOUND, kind = "device", value = id}
      end
      return false
    end
    local got, why, failure = fetch(id, name)
    if got == nil then
      return nil, why, failure
    elseif not got then
      k.listen(id, name)
      return false
    end
  end
  return true
end

-- A reader's next item, of queue 'name' (bytes: at most n) or of any it listens to, in seq order: true
-- and it; false when there's none yet; nil, why and the failure when its device fails (once what it
-- took is given), or nil and "unnamed" when it's bytes, which have no seq and must be asked for by name.
-- For the order, the empty ones are looked at again as long as anything comes: one's item can have come
-- after another was seen empty, with an earlier one in that by then. What came before its device left the
-- bus is before all that came once it was back, whose seq began again.
local function nextitem(reader, name, n)
  if name then
    local got, why, failure = ask(reader, name)
    if not got then
      return got, why, failure
    end
    return true, pop(reader.pipes[name], n)
  end
  local broken, came
  repeat
    came = false
    for queue, pipe in pairs(reader.pipes) do
      if pipe[1] == nil then
        local got, why, failure = ask(reader, queue)
        came = came or got
        broken = got == nil and {why, failure} or broken
      end
    end
  until not came
  local first
  for _, pipe in pairs(reader.pipes) do
    if type(pipe[1]) == "string" then
      return nil, "unnamed"
    elseif pipe[1] and (not first or (pipe.old > 0) ~= (first.old > 0) and pipe.old > 0
      or (pipe.old > 0) == (first.old > 0) and pipe[1].seq < first[1].seq) then
      first = pipe
    end
  end
  if first then
    return true, pop(first)
  elseif broken then
    return nil, broken[1], broken[2]
  end
  return false
end
k.nextitem = nextitem

-- Whether a reader has something to read, of the queues named: PRI (a failure too: its read says it).
local function ready(reader, names)
  for name in pairs(names) do
    if ask(reader, name) ~= false then
      return true
    end
  end
  return false
end

-- A reader's pipes begin now: empty, and what waits in the device's queues isn't theirs.
local function begin(reader, pipes)
  local now = board.queues(reader.id)
  for name, pipe in pairs(pipes) do
    local queue = now and now[name]
    local waiting = queue and queue.used + queue.prefetched or 0
    if queue and not queue.lossless then
      -- (What's said to be lost by an item waiting was lost before now: it must not be counted with
      -- what's skipped. So what the firmware has taken already is taken, for the others, and all that
      -- waits when the device is full: it may have lost some, which its next item would say with those
      -- it loses after.)
      local first = queue.used >= queue.capacity and waiting or queue.prefetched
      while first > 0 do
        local got, item = fetch(reader.id, name)
        if not got then
          waiting = 0 -- (empty before all that was counted came: a tick's trim took the rest, and nothing's left to skip)
          break
        end
        local size = type(item) == "string" and #item or 1
        first, waiting = first - size, math.max(0, waiting - size)
      end
    end
    for i = #pipe, 1, -1 do
      pipe[i] = nil
    end
    pipe.skip, pipe.lost, pipe.old = waiting, 0, 0
  end
end

-- The queues a reader listens to from now on ('names'; all its device has, when none are named): those
-- it did already go on, the others begin, and what it no longer listens to has no pipe.
local function listen(reader, queues, names)
  local pipes, new = {}, {}
  for name, lossless in pairs(queues) do
    if not names[1] or names[name] then
      pipes[name] = reader.pipes[name]
      if not pipes[name] then
        pipes[name] = {lossless = lossless, skip = 0, lost = 0, old = 0}
        new[name] = pipes[name]
      end
    end
  end
  reader.pipes = pipes
  if next(new) then
    begin(reader, new)
  end
end

-- A new reader of a device (an entry of k.devices), of all its queues or those named, from now on; and
-- its end.
local function join(device, ...)
  local reader = {id = device.id, pipes = {}}
  readers[device.id] = readers[device.id] or {}
  readers[device.id][reader] = true
  local names = {...}
  for _, name in ipairs(names) do
    names[name] = true
  end
  listen(reader, device.queues, names)
  return reader
end
k.join = join

local function leave(reader)
  local all = readers[reader.id]
  if all then
    all[reader] = nil
    if next(all) == nil then
      readers[reader.id] = nil
    end
  end
end
k.leave = leave

-- A device left the bus: its queues went with it, but for what the firmware had taken, which its files
-- are given now. Back, it's a device begun again: nothing waits in it that was there before a file was
-- opened, its seq begins again, and whoever waited for room in it asks again.
function k.left(id)
  taken[id] = (taken[id] or 0) + 1
  local names = {}
  for reader in pairs(readers[id] or {}) do
    for name, pipe in pairs(reader.pipes) do
      names[name] = pipe.lossless
    end
  end
  for name, lossless in pairs(names) do
    while not (lossless and full(id, name)) and fetch(id, name) do
    end
  end
  for reader in pairs(readers[id] or {}) do
    for _, pipe in pairs(reader.pipes) do
      pipe.skip, pipe.old = 0, #pipe
    end
  end
end

-- ---- calls --------------------------------------------------------------------------------------

-- A device refuses a command it can't take yet, and what ends that is news:
--   busy, held: another action of the device's runs (one at a time), or a field holds the robot. The
--     refusal names the id (its own, or another's: a crafting card's robot) and the queue whose news
--     ends the wait.
--   limit of a lossless queue of its own: its results fill it, as a reader's full pipe holds them up
--     (with no such reader there's always room: they're taken, or dropped). That reader's read ends it.
-- Refused so, the calling thread waits for that, it alone, and the command's given again; on a file set
-- O_NONBLOCK it's EBUSY, and poll's OUT is for when it can be asked again.
-- The queue it waits on is emptied first (into its readers' pipes), so its interrupt is down and the
-- next is news; what was in it may be that news already (it came between the refusal and the look), so
-- then it's asked again at once. A queue that can't be emptied (a reader's pipe is full) would end
-- a wait at once, so then it's asked again each tick. It's asked at most once a tick unless
-- something came (the board's state changes a tick at a time). A stop its own process gives the device,
-- or the one it waits on, ends the wait: what its threads were feeding it was stopped (ECANCELED).
local stopped = {} -- by device id: how many stops each process gave it (weakly: one that ended is forgotten)
local refused = {} -- by device id: what its last refusal waits for (give's), till that's come
local COMMAND_TRIES = 4 -- times a command is asked again at once, news having come with each refusal

-- Hears of a queue's next news, just emptied (or not: at the next tick then).
local function hear(id, name, empty)
  if empty then
    k.listen(id, name)
  else
    k.soon()
  end
end

-- How many times the calling process has stopped a device.
local function stops(id)
  return stopped[id] and stopped[id][k.caller] or 0
end

-- Whether its process stopped the device, or the one it waits on, since the request began waiting.
local function cancelled(request)
  for device, count in pairs(request.stops) do
    if stops(device) ~= count then
      return true
    end
  end
  return false
end

-- Whether what a refusal waits for can't have come: nothing taken from the queue it waits on since it
-- was refused, by anyone, and no tick gone by (a full queue: as long as nothing is, and its device is
-- there: left the bus, it's asked again, and fails or finds an empty queue).
local function waitson(wait)
  local count, empty = drain(wait.id, wait.queue)
  if count > 0 or (taken[wait.id] or 0) ~= wait.taken or wait.full and empty or not wait.full and wait.at ~= k.now() then
    return false
  end
  if not wait.full then
    hear(wait.id, wait.queue, empty)
  end
  return true
end

-- A device's method called, never waiting: true and its values, or nil, its why, no errno and the
-- failure itself. Refused only for now, the errno is EBUSY, and last comes what the wait is for.
local function give(device, method, ...)
  local id, tries = device.id, 0
  if not readers[id] then
    for name, lossless in pairs(device.queues) do
      if lossless then
        drain(id, name) -- (nobody reads its results: they never fill it)
      end
    end
  end
  while true do
    local answer = table.pack(k.invoke(id, method, ...))
    if answer[1] then
      refused[id] = nil
      if method == "stop" then
        stopped[id] = stopped[id] or setmetatable({}, {__mode = "k"})
        stopped[id][k.caller] = stops(id) + 1
      end
      return table.unpack(answer, 1, answer.n)
    end
    local why, failure = answer[2], answer[3]
    local limit = why == "limit" and device.queues[failure.of] == true -- (a lossless queue of its own)
    if not (limit or why == "busy" or why == "held") then
      return nil, why, nil, failure -- (its failure: why, no errno of its own, the failure itself)
    end
    local on, queue = limit and id or failure.id, limit and failure.of or failure.queue
    local count, empty = drain(on, queue)
    tries = tries + 1
    if count == 0 or tries >= COMMAND_TRIES then
      -- (nothing came: what ends the wait will. Or news keeps coming: the pass counts it,
      -- k.delivered, so it's asked again at the next, never forgotten.)
      local wait = {id = on, queue = queue, empty = empty, full = limit and not empty, at = count == 0 and k.now() or nil,
        taken = taken[on] or 0}
      refused[id] = wait
      return nil, why, "EBUSY", failure, wait
    end
  end
end

-- give, waiting until the device can take it (k.BLOCK meanwhile), unless it mustn't ('now').
local function command(device, now, method, ...)
  local request = k.request
  if now then
    return give(device, method, ...)
  elseif not request.waiting then
    request.stops = {[device.id] = stops(device.id)}
  elseif cancelled(request) then
    return nil, "stopped", "ECANCELED"
  elseif waitson(request.waiting) then
    return k.BLOCK
  end
  local answer = table.pack(give(device, method, ...))
  local wait = not answer[1] and answer[5]
  request.waiting = wait or nil
  if wait then
    request.stops[wait.id] = request.stops[wait.id] or stops(wait.id)
    if not wait.full then
      hear(wait.id, wait.queue, wait.empty)
    end
    return k.BLOCK
  end
  return table.unpack(answer, 1, answer.n)
end

-- The queue of a device's results (a lossless one), or nil: it takes no commands.
local function resultsof(device)
  for name, lossless in pairs(device.queues) do
    if lossless then
      return name
    end
  end
end

-- What a device that isn't idle (its sync) is waited for, its queue 'queue' emptied; nil: it's idle, or gone.
local function working(id, queue)
  local tries = 0
  while true do
    local ok, idle = k.invoke(id, "sync")
    if not ok or idle then
      return nil
    end
    local count, empty = drain(id, queue)
    tries = tries + 1
    if count == 0 or tries >= COMMAND_TRIES then
      hear(id, queue, empty)
      return {id = id, queue = queue, empty = empty, at = count == 0 and k.now() or nil, taken = taken[id] or 0}
    end
  end
end

-- A device's sync, waited for: true once it's idle (or, a sound card, once all that was queued has
-- played), k.BLOCK till then (EAGAIN, if it mustn't wait). The queue its news comes in: its results', or
-- with none, the one it has.
local function sync(device, now)
  local id, request = device.id, k.request
  while true do
    if request.waiting and waitson(request.waiting) then
      return k.BLOCK
    end
    local ok, idle, failure = k.invoke(id, "sync")
    if not ok then
      return nil, idle, nil, failure
    elseif idle then
      return true, true
    elseif now then
      return fail("EAGAIN")
    end
    request.waiting = working(id, resultsof(device) or next(device.queues))
    if request.waiting then
      return k.BLOCK
    end
  end
end

-- A device's method as its file's ioctl calls it (and a line written to the method's file in /sys): true and its
-- values; k.BLOCK, waiting; or nil, its why, an errno (nil: the failure says) and the failure itself.
local function call(device, now, method, ...)
  if not k.offered(device, method) then -- (the kernel's own: not there, as the board says of a method it hasn't)
    return nil, NOT_FOUND, nil, {why = NOT_FOUND, kind = "method", value = method}
  elseif method == "setLabel" then
    local ok, why, errno = k.setlabel(device, ...)
    if ok then
      return true -- (alone: nothing to answer)
    end
    return nil, why, errno
  elseif method == "sync" then
    return sync(device, now)
  end
  return command(device, now, method, ...)
end
k.call = call

-- Whether a device can take a command now, for poll's OUT: what last refused one has come, and it's idle,
-- as is the one it waited on (a crafting card's robot). It's asked at most once a tick unless something
-- came, as any wait for a device. (What held it can hold it yet, a field say: a command asked again may be
-- refused again.)
local function takes(device)
  local id, wait = device.id, refused[device.id]
  if wait and waitson(wait) then
    return false
  end
  refused[id] = wait and wait.id ~= id and working(wait.id, wait.queue) or working(id, resultsof(device))
  return refused[id] == nil
end

-- ---- files --------------------------------------------------------------------------------------

-- The read and write of a file with no bytes: EINVAL, as Linux's on a device whose driver has none.
local function none()
  return fail("EINVAL")
end

-- A terminal's file: the bytes typed at it (one the console reads from too: what it takes is gone, as a
-- serial line with two readers), and what's written to it.
local function terminalfile(device, reader)
  return {
    type = "device",
    events = function(self, wanted)
      local heard = reader and reader.pipes[BYTES]
      return {IN = wanted.IN and heard ~= nil and ready(reader, {[BYTES] = true}), OUT = true}
    end,
    read = function(self, n)
      if not reader.pipes[BYTES] then
        return fail("EINVAL") -- (it isn't subscribed to them)
      end
      local got, item, failure = nextitem(reader, BYTES, n)
      if got == nil then
        return failed(item, nil, failure)
      end
      return got and item or k.BLOCK
    end,
    write = function(self, data)
      local ok, why, failure = k.invoke(device.id, "write", data)
      if not ok then
        return failed(why, nil, failure)
      end
      return #data
    end,
  }
end

-- The EEPROM's file, its image: read as it was at the first read (from its start again, as it is then);
-- written, kept for one set as it closes: all of it or none, as a firmware load's commit.
local function imagefile(device)
  local id = device.id
  local data, at, written = nil, 0, nil
  return {
    type = "device",
    events = function(self)
      return {IN = true, OUT = true}
    end,
    seek = function(self, whence, offset)
      if whence ~= "set" or offset ~= 0 then
        return fail("ESPIPE")
      end
      data, at = nil, 0
      return 0
    end,
    read = function(self, n)
      if data == nil then
        local ok, got, failure = k.invoke(id, "get")
        if not ok then
          return failed(got, nil, failure)
        end
        data = got or ""
      end
      local chunk = data:sub(at + 1, at + n)
      at = at + #chunk
      return chunk
    end,
    write = function(self, bytes)
      written = written or {}
      written[#written + 1] = bytes
      return #bytes
    end,
    close = function(self)
      if written then
        local ok, why, failure = k.invoke(id, "set", table.concat(written))
        if not ok then
          return failed(why, nil, failure)
        end
      end
      return true
    end,
  }
end

-- A disk's file: its bytes from offset 0 to its capacity, as a block device's, read and written
-- where the file is (the disk's raw read and write, so an hfs disk refuses: EMEDIUMTYPE; a read-only
-- one refuses writes: EROFS). Past its end, a read gives nothing and a write ENOSPC.
local function diskfile(device)
  local id, at = device.id, 0
  local function refused(why, failure)
    local reason = type(failure) == "table" and failure.why == "denied" and failure.reason
    if reason == "hfs_disk" then
      return fail("EMEDIUMTYPE")
    elseif reason == "read_only" then
      return fail("EROFS")
    end
    return failed(why, nil, failure)
  end
  return {
    type = "device",
    events = function(self)
      return {IN = true, OUT = true}
    end,
    read = function(self, n)
      local ok, data, failure = k.invoke(id, "read", at, n)
      if not ok then
        return refused(data, failure)
      end
      data = data or ""
      at = at + #data
      return data
    end,
    write = function(self, data)
      local ok, count, failure = k.invoke(id, "write", at, data)
      if not ok then
        return refused(count, failure)
      elseif count == 0 and #data > 0 then
        return fail("ENOSPC")
      end
      at = at + count
      return count
    end,
    seek = function(self, whence, offset)
      local base = at
      if whence == "set" then
        base = 0
      elseif whence == "end" then
        local ok, capacity, failure = k.invoke(id, "getCapacity")
        if not ok then
          return failed(capacity, nil, failure)
        end
        base = capacity
      end
      if base + offset < 0 then
        return fail("EINVAL")
      end
      at = base + offset
      return at
    end,
  }
end

-- By sound card's id: what had been taken of its events (taken) as a write filled it; none: there's room.
local filled = {}

-- OSS's sample formats, by their names, and the card's for each.
local AFMT = {AFMT_U8 = "u8", AFMT_S16_LE = "s16le", AFMT_IMA_ADPCM = "ima_adpcm"}
local AFMT_NAME = {}
for name, encoding in pairs(AFMT) do
  AFMT_NAME[encoding] = name
end

-- A sound card's file, OSS's /dev/dsp: what's written plays (a write waits while the card's
-- buffer is full, as a pipe's writer does); an open starts at OSS's defaults (8000 a second,
-- unsigned 8-bit, mono), so a raw file plays as written, and what another left queued in the same
-- format plays on first. Its ioctls, by OSS's names: SNDCTL_DSP_SPEED (a rate), SNDCTL_DSP_SETFMT
-- (AFMT_U8, AFMT_S16_LE, AFMT_IMA_ADPCM), SNDCTL_DSP_CHANNELS (1 or 2), each answering what it's
-- set to; SNDCTL_DSP_GETODELAY (bytes queued), SNDCTL_DSP_RESET (they're dropped), SNDCTL_DSP_SYNC
-- (waits until they've all played). The card's own settings beyond OSS's (an ADPCM block's bytes) are its
-- methods, as any device file's ioctls (setFormat). Open to read, it's a reader of the card's events (how
-- full its buffer is), by the next ioctl; it records nothing, so it has no bytes to read. Open only to read
-- ('plays' false) it sets nothing: who watches a card leaves what it plays alone.
local function dspfile(device, plays)
  local id = device.id
  if plays then
    local ok, why, failure = k.invoke(id, "setFormat", {rate = 8000, encoding = "u8", channels = 1})
    if not ok then
      return failed(why, nil, failure)
    end
  end
  local function set(field, value, answer)
    local done, err, failure = k.invoke(id, "setFormat", {[field] = value})
    if not done then
      return failed(err, "EINVAL", failure)
    end
    local got, format, failure = k.invoke(id, "getFormat")
    if not got then
      return failed(format, nil, failure)
    end
    return answer(format)
  end
  local ops = {
    SNDCTL_DSP_SPEED = function(rate)
      return set("rate", rate, function(format) return format.rate end)
    end,
    SNDCTL_DSP_SETFMT = function(name)
      if not AFMT[name] then
        return fail("EINVAL")
      end
      return set("encoding", AFMT[name], function(format) return AFMT_NAME[format.encoding] end)
    end,
    SNDCTL_DSP_CHANNELS = function(channels)
      return set("channels", channels, function(format) return format.channels end)
    end,
    SNDCTL_DSP_GETODELAY = function()
      local got, delay, failure = k.invoke(id, "getDelay")
      if not got then
        return failed(delay, nil, failure)
      end
      return delay
    end,
    SNDCTL_DSP_RESET = function()
      local done, err, failure = k.invoke(id, "reset")
      if not done then
        return failed(err, nil, failure)
      end
      return true
    end,
    SNDCTL_DSP_SYNC = function(_, now)
      local done, why, errno, failure = sync(device, now)
      if done == nil and errno then
        return fail(errno)
      elseif done == nil then
        return failed(why, nil, failure)
      end
      return done -- (or k.BLOCK, till it has)
    end,
  }
  -- Takes the card's events, and hears of its next, which says there's room: how many came.
  local function heed()
    local came = 0
    for name in pairs(device.queues) do
      local count, empty = drain(id, name)
      came = came + count
      hear(id, name, empty)
    end
    return came
  end
  -- Whether a write would find no room: one filled the card, and no event has said there's room since.
  local function isfull()
    if filled[id] and (heed() > 0 or filled[id] ~= (taken[id] or 0)) then
      filled[id] = nil
    end
    return filled[id] ~= nil
  end
  return {
    type = "device",
    -- OUT while a write wouldn't wait.
    events = function(self, wanted)
      return {OUT = not (wanted and wanted.OUT and isfull())}
    end,
    wrote = function(size, count)
      filled[id] = count < size and (taken[id] or 0) or nil
    end,
    write = function(self, data)
      if isfull() then
        return k.BLOCK
      end
      local tries = 0
      while true do
        local done, count, failure = k.invoke(id, "write", data)
        if not done then
          return failed(count, nil, failure)
        end
        self.wrote(#data, count)
        if count > 0 or #data == 0 then
          return count
        end
        tries = tries + 1
        if heed() == 0 or tries >= COMMAND_TRIES then -- (full: its event says when it's played down to half)
          return k.BLOCK
        end
      end
    end,
    ioctl = function(self, op, arg)
      local f = ops[op]
      if not f then
        return fail("ENOTTY") -- (not OSS's: the card's own methods, by the device file)
      end
      return f(arg, self.nonblock)
    end,
    read = none,
  }
end

-- A queue's name a program gave that its device hasn't got (or its file isn't subscribed to).
local function noqueue(name)
  return nil, NOT_FOUND, "EINVAL", {why = NOT_FOUND, kind = "queue", value = type(name) == "string" and name or tostring(name)}
end

-- The queues a poll's PRI is for, as keys: those its 'queues' names (a list: {"actions"}), of those its file
-- has, or all it hears. EINVAL: a name that isn't one it has, or no list of names.
local function polled(wanted, heard, has)
  if wanted.queues == nil then
    return heard
  end
  local names = {}
  for _, name in ipairs(type(wanted.queues) == "table" and wanted.queues or {}) do
    if not has[name] then
      return noqueue(name)
    end
    names[name] = true
  end
  if not next(names) then
    return fail("EINVAL")
  end
  return names
end

-- A device's method as an ioctl's answer: the method's (true for a method that answers nothing, as a
-- Linux ioctl's 0), or why it failed (its word), EINVAL (EIO for a fault), then the failure itself, {why, ...} (its
-- fields: the device's own shape for that why).
local function answered(answer)
  if not answer[1] then
    return nil, tostring(answer[2]), errnoof(answer[4], answer[3] or "EINVAL"), answer[4]
  elseif answer.n == 1 then
    return true -- (a method that answers nothing: done)
  end
  return table.unpack(answer, 2, answer.n)
end

-- Every device file, over what it reads and writes: its device's methods as its ioctls, by name,
-- with their arguments as given (a device's own operations, as Linux's ioctls are; its own ioctls
-- come first: OSS's on a sound card's), setLabel (the kernel's: the label on its item), and, for a
-- device with queues, the kernel's two (V4L2's VIDIOC_DQEVENT and VIDIOC_SUBSCRIBE_EVENT):
--   next([queue[, n]]): the next item of a queue, or of any it's subscribed to, in seq order, waiting for
--     one. A queue of bytes must be named, and gives at most n.
--   subscribe([queue, ...]): the queues it's given and polled for, from now on; all of them, when none are
--     named.
-- Both are EBADF on a file open only to write, which has no pipes and holds no one up. They wait as any
-- call does, unless the file is set O_NONBLOCK: an item that isn't there is EAGAIN then, a command that can't be
-- taken EBUSY, a sync that isn't done EAGAIN. PRI: a queue it's subscribed to has something (of those a poll's
-- 'queues' names, when it has one). OUT: a device that does one thing at a time can take a command. ENODEV: the
-- device is gone (HUP to a poll).
local function withmethods(d, device, reader)
  local id, own, events = device.id, d.ioctl, d.events
  local close = d.close
  d.close = function(self)
    if reader then
      leave(reader)
    end
    if close then
      return close(self)
    end
    return true
  end
  local calls = {}
  function calls.next(name, n)
    if not reader then
      return fail("EBADF")
    elseif name ~= nil and not reader.pipes[name] then
      return noqueue(name)
    elseif n ~= nil and (math.type(n) ~= "integer" or n < 1) then
      return fail("EINVAL")
    end
    local got, item, failure = nextitem(reader, name, n)
    if got == nil then
      return failed(item, item == "unnamed" and "EINVAL" or nil, failure)
    end
    return got and item or k.BLOCK
  end
  function calls.subscribe(...)
    if not reader then
      return fail("EBADF")
    end
    local names = {...}
    for i = 1, select("#", ...) do
      local name = names[i]
      if type(name) ~= "string" or device.queues[name] == nil then
        return noqueue(name)
      end
    end
    for _, name in ipairs({...}) do
      names[name] = true
    end
    listen(reader, device.queues, names)
    return true
  end
  local queued = next(device.queues) ~= nil
  d.ioctl = function(self, op, ...)
    if own then
      local answer = table.pack(own(self, op, ...))
      if not (answer[1] == nil and answer[3] == "ENOTTY") then
        return table.unpack(answer, 1, answer.n)
      end
    end
    if type(op) ~= "string" then
      return fail("ENOTTY")
    elseif queued and calls[op] then
      return calls[op](...)
    end
    local answer = table.pack(call(device, self.nonblock, op, ...))
    if answer[1] == k.BLOCK then
      return k.BLOCK
    elseif answer[1] then
      if op == "write" and d.wrote then
        d.wrote(#tostring((...)), answer[2])
      end
    else
      local failure = answer[4]
      if type(failure) == "table" and failure.why == "not_found" and failure.kind == "device" then
        return failed(answer[2], nil, failure)
      end
    end
    return answered(answer)
  end
  local commands = resultsof(device) and k.offered(device, "sync")
  d.events = function(self, wanted)
    local state = events and events(self, wanted) or {}
    if commands and wanted.OUT then
      state.OUT = takes(device)
    end
    if reader then
      local names, why, errno = polled(wanted, reader.pipes, reader.pipes)
      if not names then
        return nil, why, errno
      end
      state.PRI = ready(reader, names)
    elseif not queued and k.devices.byid[id] then
      k.listen(id) -- (its going wakes a poll waiting on it)
    end
    if not k.devices.byid[id] then
      state.HUP = true -- (gone, as Linux's evdev says of one unplugged)
    end
    return state
  end
  return d
end

-- What the handles a device's methods answer are to the kernel (an internet card's request, its
-- connection): lib/modules/handle.lua, loaded at the first.
local handles
function k.handles()
  handles = handles or k.module("handle", k, {polled = polled, noqueue = noqueue, answered = answered})
  return handles
end

-- The file of a device by its type, over its bytes; any other's has none.
local FILES = {[DISK] = diskfile, [EEPROM] = imagefile, [TERMINAL] = terminalfile, [SOUND] = function(device, _, mode)
  return dspfile(device, mode ~= "r")
end}

function fs:open(path, mode, process)
  local make, device = find(path)
  if make then
    return make(process)
  elseif not device then
    return fail("ENOENT")
  end
  local d, why, errno
  local reader -- (a file open to read has a pipe a queue, from now on)
  if next(device.queues) ~= nil and (mode:sub(1, 1) == "r" or mode:find("+", 1, true)) then
    reader = join(device)
  end
  if FILES[device.type] then
    d, why, errno = FILES[device.type](device, reader, mode)
  else
    d = {type = "device", read = none, write = none}
  end
  if not d then
    if reader then
      leave(reader)
    end
    return nil, why, errno
  end
  return withmethods(d, device, reader)
end

function fs:stat(path)
  local make, device = find(path)
  if path == "/" then
    return {type = "directory", size = 0, modified = 0}
  elseif make or device then
    return {type = "device", size = 0, modified = 0}
  end
  return fail("ENOENT")
end

-- (only / is a directory here, so it's the only one listed)
function fs:list()
  local entries = {}
  for device in pairs(devices) do
    entries[#entries + 1] = {name = device, type = "device"}
  end
  for _, device in ipairs(k.devices.list) do
    entries[#entries + 1] = {name = device.name, type = "device"}
  end
  return entries
end

function fs:mkdir()
  return fail("EPERM")
end
fs.remove, fs.rename = fs.mkdir, fs.mkdir

function fs:statfs()
  return {type = "devfs", size = 0, used = 0}
end

return fs
