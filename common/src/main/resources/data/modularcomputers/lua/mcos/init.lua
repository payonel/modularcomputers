-- mcos (Lua): the kernel. The bootloader hands it its boot disk's address, then its command line
-- (words, a boot entry's options: console=<address> names the input device its console tty reads, the board's console by
-- default; init=<path> the program it starts on it, /bin/sh by default; rc=<path> the shell script
-- it runs first, to its end, /etc/rc by default; log_entries=<n> how many entries its log keeps, 200
-- by default).
--
-- Kernel and user space, as Linux keeps them: the kernel owns every resource (open files, pipes,
-- ttys, mounts, processes) and runs only on its own coroutine; a process runs its own code and
-- reaches the kernel only through syscalls (the 'sys' table it's given), which trap: board.trap()
-- stops the process where it is and returns to the kernel's resume of it (every process is one of
-- the firmware's stops), and the kernel serves the request on its own stack and thaws the process
-- with the answer. A syscall that can't finish yet (a read with nothing typed, a full pipe, a wait
-- for a child) leaves the process blocked until it can. A process is also stopped when input
-- arrives (the kernel runs its interrupt handlers at once: a ^C ends the foreground job) and when
-- its slice is spent (the timer), so processes are preempted: a busy one never keeps the others
-- (or the kernel) from running. Since a process is only ever stopped in its own code, the kernel
-- can end it at any time by dropping it (SIGKILL), and closes what it held.
--
-- Threads (user design, 2026-10-25) are tasks, as Linux's: a process is one or more of them, each a
-- coroutine of its own with its own syscall under way (so one blocked in a read leaves the others
-- running), all sharing the process's files, directory, environment, signal handlers and globals.
-- They're preempted as processes are (the firmware's timer stops whichever runs), so no thread
-- yields for another, and nothing is copied between them: a device's events are its file's, taken
-- by whichever thread reads them. The process's table is its main thread; another thread's table
-- holds only its own task's fields and reaches the process's through it (TASK). Ending the main
-- thread ends the process, and every thread with it, as POSIX's return from main does.
local root, cmdline = ...

local VERSION = "0.2"
local CONSOLE = "console" -- the device the console tty is on, unless the command line says (console=)
local INIT = "/bin/sh" -- what runs on the console, unless the command line says (init=); started again when it ends
local INIT_ARGS = {"-l"} -- a login shell, as login starts one (its /etc/profile)
local SHELL = "/bin/sh" -- what runs the boot's script
local RC = "/etc/rc" -- the boot's script, unless the command line says (rc=): run once, before init
local LOADER = "/lib/ld.lua" -- where every process starts (an ELF program's PT_INTERP): every program is Lua, native to this CPU
local MODULES = "/lib/modules/" -- the kernel's own parts
-- When init can't be started (its file missing or broken), how long before the kernel tries again.
local RESPAWN_RETRY_TICKS = 100 -- 5 seconds
local READ_SIZE = 4096 -- the most one read(2) of a file takes (a disk's most)
local TICKS_PER_SECOND = 20
local MOUNT_BASE = "/mnt" -- where disks found on the bus are mounted (sata:1 at /mnt/sata/1, id:x at /mnt/id/x)

local options = {}
for word in (cmdline or ""):gmatch("%S+") do
  local key, value = word:match("^([^=]+)=(.*)$")
  options[key or word] = value or true
end

local isfrozen, thaw = debug.isfrozen, debug.thaw
local trap = board.trap

-- What the kernel's parts share.
local k = {
  READ_SIZE = READ_SIZE,
  BLOCK = setmetatable({}, {__name = "BLOCK"}), -- a description's answer: try again when things change
  idled = 0, -- how many idle waits have ended: news may have come since one
}

-- Whether the board has been asked anything the server answers since it was last cleared: a turn's end
-- (see "the scheduler"). Every such call, not only a device's: one left out would be a loop of
-- syscalls whose turn never ended, and nothing else would run.
local called = false
for _, name in ipairs({"invoke", "read", "queues", "waitForInterrupt", "list", "type", "info", "methods", "doc",
  "setLabel", "time", "power", "getPowerSensitivity", "setPowerSensitivity", "hardware", "lastShutdown"}) do
  local call = board[name]
  board[name] = function(...)
    if name == "invoke" and k.output then
      k.output() -- (what was written to the console before it goes first)
    end
    called = true
    return call(...)
  end
end

-- A device call, as board.invoke answers it, its failure given as its why (the word) and then the
-- failure itself ({why, ...}, its fields: a busy one's id, a network one's reason): so the kernel's
-- parts match words, and a program can be given the fields. Every part of the kernel calls devices so.
local function answered(...)
  if not (...) then -- (a failure is always a table: its why and its fields)
    local _, failure = ...
    if failure.why == "not_found" and failure.kind == "device" and k.refreshdevices then
      k.refreshdevices() -- (gone: the kernel's view of the bus was out of date)
    end
    return false, failure.why, failure
  end
  return ...
end

function k.invoke(id, method, ...)
  return answered(board.invoke(id, method, ...))
end

-- The next item of a queue of a device's (or of a handle's), as board.read answers it, its failure as
-- k.invoke's: true and the item (nil: none now). At most n bytes, of a queue of bytes.
function k.read(id, queue, n)
  return answered(board.read(id, queue, n))
end

-- Device methods only the kernel calls, by device type: the board's layer, what they answer can't
-- leave the kernel (a disk's open: its handle is the filesystem's). Through /dev and /sys
-- they aren't there: an ioctl naming one answers as for a method the device doesn't have.
local KERNEL_METHODS = {storage = {open = true}}
-- And the queues only it reads: a network card's frames are its sockets' (the net module's), as a
-- NIC's rings are its driver's. A program can't read or listen to one, nor does /sys show it.
local KERNEL_QUEUES = {network = {data = true}}

-- Whether a program may call a device's method through its file (not one of the kernel's own).
function k.offered(device, method)
  local own = KERNEL_METHODS[device.type]
  return not (own and own[method])
end

-- The methods a program may call on a device (its file's ioctls), sorted.
function k.methods(device)
  local list = {}
  for _, name in ipairs(board.methods(device.id) or {}) do
    if k.offered(device, name) then
      list[#list + 1] = name
    end
  end
  table.sort(list)
  return list
end

-- A file of the kernel's, read off the boot disk itself (the VFS isn't up yet), run with its arguments.
local function kload(path, ...)
  local opened, file = k.invoke(root, "open", path)
  if not opened then
    error(path .. ": " .. tostring(file), 0)
  end
  local parts, ok, chunk = {}, nil, nil
  repeat
    ok, chunk = board.invoke(file, "read", READ_SIZE)
    parts[#parts + 1] = ok and chunk or nil
  until not (ok and chunk)
  board.invoke(file, "close")
  local at = 0
  return assert(load(function() -- (straight from the pieces read: never joined into one string)
    at = at + 1
    local piece = parts[at]
    parts[at] = nil
    return piece
  end, "=" .. path))(...)
end

-- A kernel module (lib/modules/<name>.lua).
local function module(name, ...)
  return kload(MODULES .. name .. ".lua", ...)
end

-- A device type's driver (lib/modules/drivers/<type>.lua), what its state and settings are as files in
-- /sys, loaded when it's first needed, as Linux finds a device's module on disk: nil when the boot disk
-- has none.
function k.driver(kind)
  if not kind:match("^[%w_]+$") then -- (a name, never a path)
    return nil
  end
  local path = MODULES .. "drivers/" .. kind .. ".lua"
  local ok, found = board.invoke(root, "stat", path)
  return ok and found and kload(path, k) or nil
end

k.module = module

local vfs = module("vfs", k)
local fail = vfs.fail
local tty = module("tty")
local hfs = module("hfs", k, vfs)
local devfs = module("devfs", k, vfs)
local sysfs = module("sysfs", k, vfs)
local newpipe = module("pipe", k, vfs)
local tmpfs = module("tmpfs", k, vfs)

-- The bus as the kernel last read it: each device's name (its type and its place among those of its
-- type in bus order: storage0, terminal1, as Linux's sda, ttyS0; a device the board has one slot
-- for, and nowhere else to be, is just its type: eeprom, as Linux's /dev/mem), id (the address it's used by, whatever
-- slot or cable it's on), slot path (nil when it isn't in one), type, label, and whether it has a
-- get and a set (data /dev can read and write). It may be out of date, and is correct eventually
-- (as Linux's /dev, which udev fills in after the fact): it's read again when the bus has events
-- (a device joined or left) and when a call to a device fails because the device is gone, never on a /dev
-- lookup. Nothing depends on it being fresh: an open file holds a device's id, so it reaches that
-- device or fails (ENODEV), never another one.
-- The kernel's log (Linux's ring buffer, which dmesg reads): what it saw, newest last, the oldest
-- dropped past KLOG_SIZE, or the command line's log_entries. Each: {seq, time (the world's clock, in seconds: its ticks counted from
-- the machine's, asked once), source (a device's name, or the kernel's part: kernel, mount, a
-- process), id (a device's, or ""), text}. What goes in: devices joining and leaving the bus, mounts,
-- a process that crashed past its own handler (ld's reports a program's error itself, as an exit),
-- and the kernel's own messages. Never what a device gives (the user's, 2026-12-31): as on Linux, that's
-- its file's to show, and it would push these out.
local KLOG_SIZE = 200 -- entries kept, unless the command line says (log_entries=)
local klogsize = tonumber(options.log_entries)
klogsize = klogsize and klogsize >= 1 and math.tointeger(klogsize) or KLOG_SIZE
local KLOG_TEXT = 1024 -- the most of an entry's text kept (Linux's PRINTKRB_RECORD_MAX)
local klog, klogseq, clockoffset = {}, 0, nil
function k.log(source, id, text)
  if not clockoffset then
    clockoffset = board.time() - board.uptime() -- (once: the world's clock and the machine's tick together)
  end
  klogseq = klogseq + 1
  klog[#klog + 1] = {seq = klogseq, time = (clockoffset + k.now()) / TICKS_PER_SECOND, source = source, id = id or "",
    text = text:sub(1, KLOG_TEXT)}
  if #klog > klogsize then
    table.remove(klog, 1)
  end
end

local devices = {list = {}, byname = {}, byid = {}}
k.devices = devices
local described = {} -- by id: {label, get, set, queues (those a program may read, by name: whether each is lossless)}, asked once a device (an id never changes what it is; a label is asked again each time it joins: another computer may have relabeled it)
local SINGLE = {eeprom = "eeprom"} -- the slots of devices there's only ever one of: named without a number
local LINUX = {sound = "dsp"} -- types Linux names its own way: the first without a number (OSS's dsp, then dsp1)

function k.refreshdevices()
  local list, byname, byid, counts = {}, {}, {}, {}
  local was = {}
  for _, entry in ipairs(devices.list) do
    was[entry.id] = true
  end
  for _, device in ipairs(board.list()) do
    local kind = (device.type or "device"):gsub("[^%w]", "")
    local n = counts[kind] or 0
    counts[kind] = n + 1
    local id = device.id or device.address
    local about = described[id]
    if not about then
      local info = board.info(device.address) or {}
      about = {label = info.label ~= "" and info.label or nil} -- ("": none)
      for _, method in ipairs(board.methods(device.address) or {}) do
        if method == "get" or method == "set" then
          about[method] = true
        end
      end
      about.queues = {}
      local own = KERNEL_QUEUES[device.type]
      for name, queue in pairs(board.queues(device.address) or {}) do
        if not (own and own[name]) then
          about.queues[name] = queue.lossless
        end
      end
      described[id] = about
    elseif not was[id] then
      local label = (board.info(device.address) or {}).label -- (back: relabeled elsewhere, maybe)
      about.label = label ~= "" and label or nil
    end
    local slot = device.address ~= device.id and not device.address:find("^id:") and device.address or nil
    local name = SINGLE[slot] or LINUX[kind] and LINUX[kind] .. (n == 0 and "" or n) or kind .. n
    local entry = {name = name, id = id, path = slot,
      type = device.type, label = about.label, get = about.get, set = about.set, queues = about.queues}
    list[#list + 1], byname[entry.name], byid[id] = entry, entry, entry
    if not was[id] then
      k.log(entry.name, id, "attached: " .. tostring(device.type) .. (slot and " at " .. slot or "") .. (about.label and ' "' .. about.label .. '"' or ""))
    end
  end
  for _, entry in ipairs(devices.list) do
    if not byid[entry.id] then
      k.log(entry.name, entry.id, "detached")
    end
  end
  -- /dev's names changed: inotify's notices (as udev's /dev nodes come and go), a name given to
  -- another device being both (storage1 becomes storage0 as storage0 goes).
  if k.changed then
    for name, entry in pairs(devices.byname) do
      if not byname[name] or byname[name].id ~= entry.id then
        k.changed("/dev/" .. name, "remove")
      end
    end
    for name, entry in pairs(byname) do
      if not devices.byname[name] or devices.byname[name].id ~= entry.id then
        k.changed("/dev/" .. name, "create")
      end
    end
  end
  devices.list, devices.byname, devices.byid = list, byname, byid
  return list
end

-- printk: the kernel's messages go to the console.
local console
local function printk(text)
  k.log("kernel", "", text)
  console:write("mcos: " .. text .. "\n")
end

-- ---- interrupts ---------------------------------------------------------------------------------

-- The interrupt handler, run whenever the kernel gets control (a process stopped for input or by the
-- timer, a syscall, waking from idle): the console tty's line discipline, over its device's ring.
local function interrupt()
  console:pump()
end

-- ---- processes ----------------------------------------------------------------------------------

-- Processes by pid; each: {pid, ppid, pgid, path, argv, co, fds, cwd, environ, tty, handlers (by
-- signal: "ignore", or a function), frames (its handlers under way: see "signals"), request (the
-- syscall it's asking for: {name, args...}, its answer put in the name's place), blocked, zombie, status}.
local processes = {}
local order = {} -- pids in the order they run (round robin)
-- The task running, nil in the kernel: whose syscall a trap is (a process's main thread, a thread, or a
-- signal's handler on one).
local running
local nextpid = 1
local kernel = {pid = 0, cwd = "/", fds = {}, environ = {PATH = "/bin", HOME = "/"}, handlers = {}}

local SIGNALS = {SIGHUP = 1, SIGINT = 2, SIGKILL = 9, SIGSEGV = 11, SIGPIPE = 13, SIGTERM = 15, SIGCHLD = 17, SIGWINCH = 28}
-- What a signal does when a process hasn't said: end it, or nothing.
local IGNORED_BY_DEFAULT = {SIGCHLD = true, SIGWINCH = true}

local function children(parent)
  local list = {}
  for _, pid in ipairs(order) do
    local p = processes[pid]
    if p.ppid == parent.pid then
      list[#list + 1] = p
    end
  end
  return list
end

-- File descriptors point at open file descriptions, shared (with a count) after dup or spawn.
local function hold(description)
  description.refs = (description.refs or 0) + 1
  return description
end

local function release(description)
  description.refs = description.refs - 1
  if description.refs == 0 then
    return vfs.close(description)
  end
  return true
end

-- The lowest descriptor free in a process, at or after 'from'. There's always one: how many files may be
-- open is for what's opened to say (a disk's limit), and each costs some of the computer's RAM.
local function lowestfd(p, from)
  local fd = from or 0
  while p.fds[fd] ~= nil do
    fd = fd + 1
  end
  return fd
end

local respawn

-- ---- threads -----------------------------------------------------------------------------------

-- A thread's own fields; the rest of a thread's table is its process's, read and written through.
local OWN = {co = true, request = true, blocked = true, wakeat = true, tid = true, proc = true,
  results = true, ended = true, frames = true, on = true, signal = true, again = true}

-- A task's __close: a syscall it was making ends, answered or given up (systable).
local function giveup(t)
  rawset(t, "request", nil)
end

local PROCESS = {__close = giveup} -- the metatable of a process's table (its main thread's task)

-- A thread of process 'p' (or a signal handler's frame on one): its own task's fields here, everything
-- else the process's. Its own fields never read through, even unset: a new thread isn't blocked
-- because its main thread is, nor asking what its main thread asks.
local function task(p, tid, co)
  return setmetatable({tid = tid, proc = p, co = co, blocked = false}, {
    __close = giveup,
    __index = function(t, key)
      if OWN[key] then
        return nil
      end
      return p[key]
    end,
    __newindex = function(t, key, value)
      if OWN[key] then
        rawset(t, key, value)
      else
        p[key] = value
      end
    end,
  })
end

-- What runs of a thread: the handler under way on it, the last begun, or the thread itself.
local function front(t)
  local frames = t.frames
  return frames and frames[#frames] or t
end

-- A process's tasks, in the order they run: its main thread (the process), then its threads, each its
-- handler while one is under way.
local function tasks(p)
  local list = {front(p)}
  for _, t in ipairs(p.threads or {}) do
    list[#list + 1] = front(t)
  end
  return list
end

-- The thread a task is: itself, or the one a handler's frame is on (what a handler does, its thread
-- does: its id, its mutexes).
local function threadid(t)
  return rawget(t, "on") or t
end

-- A thread's handlers dropped where they are, with it.
local function dropframes(t)
  for _, frame in ipairs(t.frames or {}) do
    board.removestop(frame.co)
  end
  t.frames = nil
end

-- A thread ends (returned, failed, or cancelled): its coroutine dropped where it stopped (never
-- closed: its __close handlers would run on the kernel's coroutine), its mutexes let go, its results
-- kept for the thread that joins it.
local function endthread(t, results)
  dropframes(t)
  if t.co then
    board.removestop(t.co)
    t.co = nil
  end
  t.ended, t.results = true, results
  t.request, t.blocked = nil, false
  for _, mutex in pairs(t.proc.mutexes or {}) do
    if mutex.owner == t then
      mutex.owner = nil
    end
  end
end

-- A zombie reaped: gone from the table and the run order.
local function reap(p)
  processes[p.pid] = nil
  for i, pid in ipairs(order) do
    if pid == p.pid then
      table.remove(order, i)
      return
    end
  end
end

-- A process's end, once its files are closed: its children go to the kernel, and it waits as a
-- zombie for its parent.
local function finish(p, how, value)
  p.closing = nil
  if p.tty and p.tty.session == p.pid then
    p.tty.session = nil -- its session's over: the tty is free for another
  end
  p.zombie, p.status = true, {how, value}
  p.request, p.blocked = nil, false
  for _, child in ipairs(children(p)) do
    if child.zombie then
      reap(child) -- an orphan that had ended: the kernel reaps it (as init reaps orphans)
    else
      child.ppid = 0
    end
  end
  if p.ppid == 0 then
    reap(p) -- the kernel's own child: reaped at once
    if p.respawn or p.sysinit then
      respawn() -- (after the boot's script: init's first start)
    end
  end
end

-- An ending process's files whose last close waits (a disk's, committing what was written: hfs's
-- flush): each asked again, and closed once it's done; once none are left, the process finishes. With
-- 'drop' (SIGKILL, a poweroff) they're closed at once, with no wait. True when any closed.
local function closing(p, drop)
  local left, closed = {}, false
  for _, pending in ipairs(p.closing) do
    local ok = k.BLOCK
    if not drop then
      k.request = pending.request -- (what a flush that blocks keeps, as a syscall's)
      ok = pending.description:flush()
      k.request = nil
    end
    if ok == k.BLOCK and not drop then
      left[#left + 1] = pending
    else
      release(pending.description)
      closed = true
    end
  end
  p.closing = left
  if #left == 0 then
    finish(p, p.ending[1], p.ending[2])
  end
  return closed
end

-- A process ends: everything it held is let go (its files closed, as Linux's exit_files: data it
-- wrote reaches the disk; a file's last close waits till the disk has it, as filp_close flushes;
-- SIGKILL doesn't wait), then it finishes.
local function exit(p, how, value)
  if p.zombie then
    return
  end
  p = rawget(p, "proc") or p -- (a thread's exit is its process's)
  if p.zombie then
    return
  end
  if p.closing then
    if how == "killed" and value == "SIGKILL" then
      p.ending = {how, value}
      closing(p, true) -- (killed while they waited)
    end
    return
  end
  for _, t in ipairs(p.threads or {}) do
    endthread(t, table.pack(false, "killed")) -- (its threads end with it)
  end
  p.threads = {}
  dropframes(p)
  if p.co then
    board.removestop(p.co)
    p.co = nil -- dropped where it stopped: none of its code runs (SIGKILL)
  end
  p.closing, p.ending = {}, {how, value}
  local drop = how == "killed" and value == "SIGKILL"
  for fd, description in pairs(p.fds) do
    p.fds[fd] = nil
    if description.refs == 1 and description.flush and not drop then
      p.closing[#p.closing + 1] = {description = description, request = {"close"}}
    else
      release(description)
    end
  end
  closing(p, drop)
end

-- ---- signals ------------------------------------------------------------------------------------

-- A handler's frame on thread 'on', ready to run.
local function newframe(on, signal, handler)
  local co = coroutine.create(function()
    handler(signal)
  end)
  local frame = task(rawget(on, "proc") or on, rawget(on, "tid") or on.pid, co)
  frame.on, frame.signal = on, signal
  local frames = on.frames or {}
  frames[#frames + 1] = frame
  on.frames = frames
  board.addstop(co)
end

-- Delivers a signal to a thread (a process's, its main one): ignored, or it ends the process, or its
-- handler begins, now, as Linux's: on a stack of its own (a new coroutine: a thread stopped anywhere
-- is never entered) in place of the thread, which goes on where it was once the handler returns; the
-- process's other threads run meanwhile. A blocked syscall returns EINTR then. The handler is a frame
-- on its thread: a task that is the thread (its id, its mutexes) while it runs. Another signal's
-- handler comes over it; its own signal waits till it returns, and comes once however often it was sent
-- (as Linux blocks a signal in its handler, and keeps one pending).
local function post(p, signal)
  if p.zombie or p.closing and signal ~= "SIGKILL" then
    return -- (only SIGKILL stops an exit)
  end
  local disposition = signal ~= "SIGKILL" and p.handlers[signal]
  if disposition == "ignore" or (not disposition and IGNORED_BY_DEFAULT[signal]) then
    return
  elseif type(disposition) ~= "function" then
    p.killed = signal
    return
  end
  local on = threadid(p)
  for _, frame in ipairs(on.frames or {}) do
    if frame.signal == signal then
      frame.again = true
      return
    end
  end
  local stopped = front(on)
  if not pcall(newframe, on, signal, disposition) then -- (no memory for it: ended, as Linux ends a process with no room for the handler's stack)
    p.killed = "SIGSEGV"
    return
  end
  if stopped.blocked then
    stopped.request[1] = table.pack(true, fail("EINTR"))
    stopped.blocked, stopped.request, stopped.wakeat = false, nil, nil
  end
end

-- A handler returned: its thread goes on, or the handler again if its signal came meanwhile.
local function endframe(frame)
  board.removestop(frame.co)
  local on = frame.on
  table.remove(on.frames) -- (the last: only the last runs)
  if #on.frames == 0 then
    on.frames = nil
  end
  if frame.again then
    post(on, frame.signal)
  end
end

local function signalgroup(pgid, signal)
  for _, pid in ipairs(order) do
    local p = processes[pid]
    if p.pgid == pgid then
      post(p, signal)
    end
  end
end

local syscalls = {}

-- The syscall table a process is given: each traps to the kernel and returns its answer.
local function systable(p)
  -- (each made the first time the process looks it up: most use a few, and a syscall costs a
  -- process nothing until it does)
  return setmetatable({SIGNALS = SIGNALS}, {__index = function(sys, name)
    if not syscalls[name] then
      return nil
    end
    local function call(...)
      -- The task that's calling: a thread of the process, or a signal's handler. Closed as the call
      -- ends (giveup): given up between its asking and its trap (an error a debug hook raised there),
      -- it isn't asked for any more, so the kernel never makes it later.
      local me <close> = running
      if not me then
        error("sys." .. name .. ": not called from its process", 2) -- (a __gc the kernel's coroutine ran)
      end
      local request = table.pack(name, ...)
      repeat -- (again if another call of the task's took its trap: a __gc's, a debug hook's)
        me.request = request
        trap()
      until request[1] ~= name -- (its answer is put there: no new field, which would cost each call a rehash)
      local reply = request[1]
      return table.unpack(reply, 2, reply.n)
    end
    sys[name] = call
    return call
  end})
end

local function copy(t)
  local c = {}
  for key, value in pairs(t) do
    c[key] = value
  end
  return c
end

-- copy_from_user: a table a process passed, copied raw (next, never pairs or an index: none of its
-- metamethods runs on the kernel's stack), strings, numbers and booleans only, tables one level
-- deeper; nil if it isn't a table.
local function fromuser(t, deeper)
  if type(t) ~= "table" then
    return nil
  end
  local c = {}
  local key, value = next(t)
  while key ~= nil do
    local kind = type(value)
    if kind == "table" then
      c[key] = deeper and fromuser(value) or nil
    elseif kind == "string" or kind == "number" or kind == "boolean" then
      c[key] = value
    end
    key, value = next(t, key)
  end
  return c
end

-- A new process's globals: Lua's base library (no board: the hardware is the kernel's) and its
-- syscalls; the loader (/lib/ld.lua) adds the rest (io, os, require).
local BASE = {"assert", "error", "getmetatable", "ipairs", "next", "pairs", "pcall", "rawequal", "rawget",
  "rawlen", "rawset", "select", "setmetatable", "tonumber", "tostring", "type", "xpcall", "_VERSION",
  "collectgarbage"}
local LIBRARIES = {"coroutine", "string", "table", "math", "utf8"}

local function environment(p)
  local env = {}
  for _, name in ipairs(BASE) do
    env[name] = _G[name]
  end
  for _, name in ipairs(LIBRARIES) do
    env[name] = copy(_G[name])
  end
  env.load = function(chunk, name, mode, scope)
    return load(chunk, name, mode, scope or env)
  end
  -- (for error reports, and its debug hooks: a process reaches only coroutines of its own; the rest of debug is the kernel's)
  env.debug = {traceback = debug.traceback, sethook = debug.sethook, gethook = debug.gethook}
  env._G = env
  env.sys = systable(p)
  return env
end

-- Memory: a new process's stack is made without the emergency collection other allocations get
-- (Lua's), and a compile needs a lot for a moment, so with garbage about either could fail though
-- there's room. Past half the RAM, the kernel collects first (as Linux reclaims memory before a fork
-- or a big allocation would fail).
local RECLAIM_SHARE = 0.5 -- of the RAM in use (counted with the firmware's own) before a spawn collects
local KIB = 1024
local ram = board.hardware().memoryTotal or 0

local function reclaim()
  if collectgarbage("count") * KIB > ram * RECLAIM_SHARE then
    collectgarbage("collect")
  end
end

-- Program images, shared (as the page cache shares a program's text between the processes running
-- it): a Lua file is compiled once, as function(_ENV, ...) around its text, and each process runs it
-- with its own globals, so the compiled code (the most of a program's memory) is in memory once.
-- Kept while some process holds one (weak), and compiled again when the file changes.
local images = setmetatable({}, {__mode = "v"}) -- by path and what the file was (size, modified)

local function image(path)
  local st, why, errno = vfs.stat(path)
  if not st then
    return nil, why, errno
  elseif st.type == "directory" then
    return fail("EISDIR")
  end
  path = st.path -- (by where links lead: one image for every name of a file)
  local key = path .. ":" .. st.size .. ":" .. tostring(st.modified)
  if images[key] then
    return images[key]
  end
  reclaim() -- (compiling takes far more for a moment than the image keeps)
  local parts, chunk
  parts, why, errno = vfs.readparts(path)
  if not parts then
    return nil, why, errno
  end
  parts[1] = parts[1] and (parts[1]):gsub("^#![^\n]*", "") -- a #! line is the kernel's (its line stays, empty)
  -- compiled straight from the pieces read, inside function(_ENV, ...) ... end: the text is never
  -- joined into one string (nor copied to wrap it), and each piece goes once the compiler has it
  local n, at = #parts, 0
  chunk, why = load(function()
    at = at + 1
    local piece = at == 1 and "return function(_ENV, ...) " or parts[at - 1] or at == n + 2 and "\nend" or nil
    parts[at - 1] = nil
    return piece
  end, "=" .. path, "t", {})
  if not chunk then
    return nil, why, "ENOEXEC"
  end
  images[key] = chunk()
  return images[key]
end

-- posix_spawn: a new process running 'path' (through the loader) with 'argv', as the parent's
-- child. opts: fds (the child's descriptors: {[0] = a parent fd, ...}; 0, 1 and 2 are inherited
-- when not given, the others aren't: close-on-exec), env (its environment; the parent's when not
-- given), ignore (signals it starts ignoring, as an async list's SIGINT), pgid (0: a group of its
-- own), setsid (a session of its own, as glibc's POSIX_SPAWN_SETSID: its own group; its controlling
-- tty is its stdin's, if that's a tty of no session, as login_tty makes it, and it's in front there;
-- else it has none, so no tty's signals reach it: a daemon). A descriptor mapped to false starts
-- closed in the child (a shell's n>&-), even 0, 1 or 2.
local function spawn(parent, path, argv, opts)
  opts = opts or {}
  reclaim()
  path = vfs.normalize(path, parent.cwd)
  local st, why, errno = vfs.stat(path)
  if not st then
    return nil, why, errno
  elseif st.type == "directory" then
    return fail("EACCES")
  end
  local loader
  loader, why, errno = image(LOADER)
  if not loader then
    return nil, why, errno
  end
  local p = setmetatable({
    pid = nextpid, ppid = parent.pid, pgid = parent.pgid, path = path, argv = argv or {},
    fds = {}, cwd = parent.cwd, environ = copy(opts.env or parent.environ), tty = parent.tty,
    handlers = {}, threads = {}, mutexes = {},
  }, PROCESS)
  local env = environment(p)
  if opts.pgid == 0 or opts.setsid then
    p.pgid = p.pid
  end
  for signal, disposition in pairs(parent.handlers) do
    if disposition == "ignore" then
      p.handlers[signal] = "ignore" -- ignored stays ignored across exec; handlers don't
    end
  end
  for _, signal in ipairs(opts.ignore or {}) do
    p.handlers[signal] = "ignore"
  end
  for _, signal in ipairs(opts.default or {}) do
    p.handlers[signal] = nil -- (posix_spawn's SETSIGDEF: as system(3) gives its child back its ^C)
  end
  local map = opts.fds or {}
  for fd = 0, 2 do
    if map[fd] == nil and parent.fds[fd] then
      map[fd] = fd
    end
  end
  for fd, from in pairs(map) do
    local description = from ~= false and parent.fds[from]
    if math.type(fd) ~= "integer" or fd < 0 or (from ~= false and not description) then
      for _, held in pairs(p.fds) do
        release(held)
      end
      return fail("EBADF")
    end
    p.fds[fd] = description and hold(description) or nil
  end
  if opts.setsid then
    -- a session of its own: its controlling tty is its stdin's, if that's a tty no session has
    -- (as login_tty does after setsid), and it's in front there; else it has none
    local t = p.fds[0] and p.fds[0].tty
    p.tty = t and not t.session and t or nil
    if p.tty then
      p.tty.session, p.tty.foreground = p.pid, p.pgid
    end
  end
  p.co = coroutine.create(function()
    return loader(env, path, table.unpack(p.argv))
  end)
  board.addstop(p.co)
  nextpid = nextpid + 1
  processes[p.pid] = p
  order[#order + 1] = p.pid
  return p
end

-- The time, in ticks, read once a pass of the scheduler (a board call).
local now

-- The time, for the kernel's parts (a board call, once a pass).
function k.now()
  now = now or board.uptime()
  return now
end

-- Whether a time a program gave is one to wait: a number of seconds, none or more (not NaN).
local function istime(seconds)
  return type(seconds) == "number" and seconds >= 0
end

-- When a request's wait of so many seconds ends, in ticks: counted from when it was first served (a
-- float when it's too long for ticks to count: never, then).
local function deadline(request, seconds)
  request.deadline = request.deadline or k.now() + math.ceil(seconds * (TICKS_PER_SECOND + 0.0))
  return request.deadline
end

-- ---- syscalls -----------------------------------------------------------------------------------
-- Each: (process, request, args...) -> its answer, or k.BLOCK to be asked again when things change.

local function description(p, fd)
  local d = math.type(fd) == "integer" and p.fds[fd]
  if not d then
    return fail("EBADF")
  end
  if d.mount and d.mount.gone then
    return fail("EIO") -- its filesystem was taken away (the disk left)
  end
  return d
end

-- A file's status flags (fcntl's F_GETFL and F_SETFL, open's), kept on its description, so every
-- descriptor of it (a dup, a child's) has them, as on Linux. O_NONBLOCK: a call that would wait fails
-- instead (EAGAIN); without it, they wait.
local function setflags(d, flags)
  if type(flags) ~= "table" then
    return fail("EINVAL")
  end
  flags = fromuser(flags)
  for name in pairs(flags) do
    if name ~= "O_NONBLOCK" then
      return fail("EINVAL") -- (a name mistyped would go unseen)
    end
  end
  d.nonblock = flags.O_NONBLOCK == true
  return true
end

-- A call's answer, as its file's flags say: one that would wait (k.BLOCK) fails at once on a file set
-- O_NONBLOCK, with 'errno'.
local function unwaiting(p, d, errno, answer, ...)
  if answer == k.BLOCK and d.nonblock then
    p.wakeat = nil
    return fail(errno)
  end
  return answer, ...
end

-- A syscall on a file descriptor: f(p, request, description, fd, args...), given an open one.
local function withfd(f)
  return function(p, request, fd, ...)
    local d, why, errno = description(p, fd)
    if not d then
      return nil, why, errno
    end
    return f(p, request, d, fd, ...)
  end
end

-- One that may wait, unless its file is set O_NONBLOCK.
local function waiting(f)
  return withfd(function(p, request, d, ...)
    return unwaiting(p, d, "EAGAIN", f(p, request, d, ...))
  end)
end

local function path(p, given)
  if type(given) ~= "string" then
    return nil
  end
  return vfs.normalize(given, p.cwd)
end

-- open(path[, mode[, flags]]): fopen's modes; flags, {O_NONBLOCK = true}.
function syscalls.open(p, request, file, mode, flags)
  mode = mode or "r"
  local at = path(p, file)
  if not at or flags ~= nil and not setflags({}, flags) then
    return fail("EINVAL")
  end
  local fd = lowestfd(p)
  local d, why, errno = vfs.open(at, mode:gsub("b", ""), p)
  if not d then
    return nil, why, errno
  end
  if flags then
    setflags(d, flags)
  end
  p.fds[fd] = hold(d)
  return fd
end

-- fcntl(fd, "F_GETFL"): the file's flags, {O_NONBLOCK = true or false}; fcntl(fd, "F_SETFL", flags):
-- sets them (one left out is off).
syscalls.fcntl = withfd(function(p, request, d, fd, command, flags)
  if command == "F_GETFL" then
    return {O_NONBLOCK = d.nonblock == true}
  elseif command == "F_SETFL" then
    return setflags(d, flags)
  end
  return fail("EINVAL")
end)

syscalls.close = withfd(function(p, request, d, fd)
  if d.refs == 1 and d.flush then -- (its last close: what was written is the disk's first, waiting if it must)
    local ok, why, errno = d:flush()
    if ok == k.BLOCK then
      return k.BLOCK -- (its descriptor stays open meanwhile)
    elseif not ok then
      p.fds[fd] = nil
      release(d)
      return nil, why, errno
    end
  end
  p.fds[fd] = nil
  return release(d)
end)

syscalls.read = waiting(function(p, request, d, fd, n)
  if not d.read then
    return fail(d.type == "directory" and "EISDIR" or "EBADF")
  end
  return d:read(math.type(n) == "integer" and n > 0 and n or READ_SIZE, p, request) -- (a tty's raw read times itself)
end)

-- Writes all of 'data', waiting for room as long as it takes (a pipe's reader); the count written. On a
-- file set O_NONBLOCK, what there's room for now: fewer, or EAGAIN when there's none.
syscalls.write = waiting(function(p, request, d, fd, data)
  if not d.write then
    return fail("EBADF")
  end
  if type(data) == "number" then
    data = tostring(data)
  elseif type(data) ~= "string" then
    return fail("EINVAL")
  end
  request.done = request.done or 0
  while request.done < #data do
    local count, why, errno, failure = d:write(request.done == 0 and data or data:sub(request.done + 1))
    if count == k.BLOCK then
      return d.nonblock and request.done > 0 and request.done or k.BLOCK
    elseif not count then
      if errno == "EPIPE" then
        post(p, "SIGPIPE")
      end
      return nil, why, errno, failure
    end
    request.done = request.done + count
  end
  return request.done
end)

syscalls.lseek = withfd(function(p, request, d, fd, offset, whence)
  if not d.seek then
    return fail("ESPIPE")
  end
  return d:seek(whence or "set", offset or 0)
end)

syscalls.getdents = withfd(function(p, request, d)
  if not d.getdents then
    return fail("ENOTDIR")
  end
  return d:getdents()
end)

syscalls.dup = withfd(function(p, request, d, fd, from)
  if from ~= nil and (math.type(from) ~= "integer" or from < 0) then
    return fail("EINVAL")
  end
  local new = lowestfd(p, from)
  p.fds[new] = hold(d)
  return new
end)

function syscalls.pipe(p)
  local r = lowestfd(p)
  local w = lowestfd(p, r + 1)
  local reader, writer = newpipe()
  p.fds[r], p.fds[w] = hold(reader), hold(writer)
  return r, w
end

-- openpty(): a pseudo-terminal, as openpty(3): its master end (the program playing the terminal:
-- what it writes is typed, what it reads was shown) and its terminal end, a tty
-- (lib/modules/pty.lua, loaded at the first).
local newpty
function syscalls.openpty(p)
  local m = lowestfd(p)
  local s = lowestfd(p, m + 1)
  newpty = newpty or module("pty", k, vfs, tty)
  local master, terminal = newpty()
  p.fds[m], p.fds[s] = hold(master), hold(terminal)
  return m, s
end

-- An ioctl's answer that's a handle (an internet request) becomes a new file of the program that
-- asked, as KVM's KVM_CREATE_VM gives a descriptor: closed by it, or with it (handle.lua's). One accepted
-- is open already.
local function handedout(p, op, answer, ...)
  if type(answer) ~= "userdata" then
    return answer, ...
  end
  local file = k.handles().file(answer, op == "accept")
  local fd = lowestfd(p)
  p.fds[fd] = hold(file)
  return fd, ...
end

-- isatty, and the terminal's ioctls by their Linux names: TCGETS and TCSETS (termios flags, as a
-- table), TIOCGWINSZ (columns, rows: a terminal's own, asked each time), TIOCSWINSZ ({columns,
-- rows}: a pty's size, set by its master; on any tty, SIGWINCH to the program in front, as Linux's),
-- TIOCSTI (bytes put in as if typed), on a tty or a pty's master; a socket's are net's; a device
-- file's own (a sound card's, OSS's) are its file's.
local net -- (lib/modules/net.lua, once a socket is made)
syscalls.ioctl = waiting(function(p, request, d, fd, op, ...)
  local arg = ...
  if d.type == "socket" then
    return (d.family or net).ioctl(d, op, type(arg) == "table" and fromuser(arg) or arg)
  elseif d.ioctl then
    -- a device file's: its own ioctls, and its device's methods (arguments copied in, as a call's;
    -- as many as given: a method called with none is a stream's take, served from what's come)
    local args = table.pack(...)
    for i = 1, args.n do
      local kind = type(args[i])
      if kind == "table" then
        args[i] = fromuser(args[i], true)
      elseif kind ~= "nil" and kind ~= "string" and kind ~= "number" and kind ~= "boolean" then
        return fail("EINVAL") -- (a function: no device takes one, and the board raises an error for it, here the kernel's)
      end
    end
    return handedout(p, op, d:ioctl(op, table.unpack(args, 1, args.n)))
  elseif d.type ~= "tty" and d.type ~= "pty" then
    return fail("ENOTTY")
  end
  local t = d.tty
  if op == "TCGETS" then
    return copy(t.flags)
  elseif op == "TCSETS" and type(arg) == "table" then
    t:setattr(fromuser(arg))
    return true
  elseif op == "TIOCGWINSZ" and t.size then
    return t.size[1], t.size[2]
  elseif op == "TIOCSWINSZ" and type(arg) == "table" and math.type(arg[1]) == "integer" and math.type(arg[2]) == "integer" then
    if not t.device then
      t.size = {arg[1], arg[2]} -- a pty's: its master says how big its terminal is (a device says for itself)
    end
    k.ttysignal(t, "SIGWINCH") -- its size changed: the program in front looks again
    return true
  elseif op == "TIOCGWINSZ" and t.device then
    local ok, width, height = board.invoke(t.device, "getSize")
    if ok then
      return width, height
    end
  elseif op == "TIOCSTI" and type(arg) == "string" then
    t:receive(arg) -- input, as if typed (Linux's TIOCSTI): a shell gives back what it read ahead
    return true
  end
  return fail("EINVAL")
end)

function syscalls.isatty(p, request, fd)
  local d = description(p, fd)
  return d ~= nil and d.type == "tty"
end

-- Syscalls on paths (made absolute from the process's working directory), answered by the VFS:
-- stat, lstat (a link itself: type "link", its target), readlink, realpath (every link followed),
-- mkdir, unlink, rmdir, umount, statfs ({type, size, used}), image (a Lua file's shared image: see images; a compile's error is
-- ENOEXEC), and with two paths rename and link (a hard link).
local ONE_PATH = {stat = vfs.stat, lstat = vfs.lstat, readlink = vfs.readlink, realpath = vfs.realpath,
  mkdir = vfs.mkdir, umount = vfs.umount, statfs = vfs.statfs, image = image,
  unlink = function(at)
    return vfs.remove(at, false)
  end,
  rmdir = function(at)
    return vfs.remove(at, true)
  end}
for name, f in pairs(ONE_PATH) do
  syscalls[name] = function(p, request, file)
    local at = path(p, file)
    if not at then
      return fail("EINVAL")
    end
    return f(at)
  end
end
for name, f in pairs({rename = vfs.rename, link = vfs.link}) do
  syscalls[name] = function(p, request, from, to)
    local a, b = path(p, from), path(p, to)
    if not (a and b) then
      return fail("EINVAL")
    end
    return f(a, b)
  end
end

-- symlink(target, path): a symbolic link at path; the target is kept as given (relative: from the
-- link's directory, when it's followed).
function syscalls.symlink(p, request, target, file)
  local at = path(p, file)
  if type(target) ~= "string" or not at then
    return fail("EINVAL")
  end
  return vfs.symlink(target, at)
end

function syscalls.chdir(p, request, file)
  local at = path(p, file)
  if not at then
    return fail("EINVAL")
  end
  local st, why, errno = vfs.stat(at)
  if not st then
    return nil, why, errno
  elseif st.type ~= "directory" then
    return fail("ENOTDIR")
  end
  p.cwd = st.path -- where links led (getcwd gives the real path, as Linux's does)
  return true
end

function syscalls.getcwd(p)
  return p.cwd
end

-- mount(source, target[, type]): a disk (its bus address: an hfs disk) or a kernel filesystem
-- ("devfs", "sysfs", "tmpfs") on a path.
function syscalls.mount(p, request, source, target, fstype)
  local at = path(p, target)
  if type(source) ~= "string" or not at then
    return fail("EINVAL")
  end
  local fs
  if fstype == "devfs" or source == "devfs" then
    fs = devfs
  elseif fstype == "sysfs" or source == "sysfs" then
    fs = sysfs
  elseif fstype == "tmpfs" or source == "tmpfs" then
    fs = tmpfs()
  else
    local ok, kind = board.invoke(source, "type")
    if not ok or kind ~= "storage" then
      return fail("ENODEV")
    end
    local _, mode = board.invoke(source, "getMode")
    if mode ~= "hfs" then
      return fail("EINVAL") -- a raw disk: no filesystem the kernel knows
    end
    fs = hfs(source)
  end
  local ok, why, errno = vfs.mount(vfs.realpath(at) or at, fs, source)
  if ok then
    local device = devices.byid[source] or devices.byid["id:" .. source]
    k.log("mount", device and device.id or "", (fstype or source) .. " on " .. (vfs.realpath(at) or at))
  end
  return ok, why, errno
end

-- What's mounted (Linux's /proc/mounts): {source, path, type} each.
function syscalls.mounts()
  local list = {}
  for i, mount in ipairs(vfs.mounts) do
    list[i] = {source = mount.source, path = mount.path, type = mount.fs.type}
  end
  table.sort(list, function(a, b)
    return a.path < b.path
  end)
  return list
end

function syscalls.spawn(p, request, file, argv, opts)
  if type(file) ~= "string" or (argv ~= nil and type(argv) ~= "table") then
    return fail("EINVAL")
  end
  local child, why, errno = spawn(p, file, fromuser(argv), fromuser(opts, true))
  if not child then
    return nil, why, errno
  end
  return child.pid
end

-- waitpid(pid | -1[, "nohang"]): a child that ended, reaped: its pid, how ("exited" or "killed")
-- and its status or signal (luaposix's wait); 0 with nohang when none has.
function syscalls.waitpid(p, request, pid, option)
  pid = pid or -1
  local any = false
  for _, child in ipairs(children(p)) do
    if pid == -1 or child.pid == pid then
      any = true
      if child.zombie then
        reap(child)
        return child.pid, child.status[1], child.status[2]
      end
    end
  end
  if not any then
    return fail("ECHILD")
  end
  if option == "nohang" then
    return 0
  end
  return k.BLOCK
end

function syscalls.exit(p, request, code)
  exit(p, "exited", math.type(code) == "integer" and code or 0)
  return k.BLOCK -- (never answered: it's gone)
end

function syscalls.getpid(p)
  return p.pid
end

-- kill(pid, signal): a process; a negative pid is a process group.
function syscalls.kill(p, request, pid, signal)
  signal = signal or "SIGTERM"
  if not SIGNALS[signal] or math.type(pid) ~= "integer" then
    return fail("EINVAL")
  end
  if pid < 0 then
    signalgroup(-pid, signal)
    return true
  end
  local target = processes[pid]
  if not target or target.zombie then
    return fail("ESRCH")
  end
  post(target, signal)
  return true
end

-- signal(name, handler | "ignore" | "default"): what the process does with a signal; the old one.
function syscalls.signal(p, request, signal, disposition)
  if not SIGNALS[signal] or signal == "SIGKILL" then
    return fail("EINVAL")
  end
  local old = p.handlers[signal] or "default"
  if disposition == "default" or disposition == nil then
    p.handlers[signal] = nil
  elseif disposition == "ignore" or type(disposition) == "function" then
    p.handlers[signal] = disposition
  else
    return fail("EINVAL")
  end
  return old
end

-- The devices on the bus, as the kernel knows them (it may be a moment behind): {name, id, path,
-- type, label, get, set} each, in bus order (lsdev).
function syscalls.devices()
  local list = {}
  for i, device in ipairs(devices.list) do
    list[i] = copy(device)
    list[i].queues = nil -- (the kernel's: /sys says a device's queues)
  end
  return list
end

-- The environment it was started with (execve's envp); the process keeps its own copy.
function syscalls.environ(p)
  return copy(p.environ)
end

-- ---- threads' syscalls --------------------------------------------------------------------------

-- thread(f, ...): a new thread of the process, running f(...): its id (a tid, from the pids' numbers).
function syscalls.thread(p, request, f, ...)
  if type(f) ~= "function" then
    return fail("EINVAL")
  end
  local proc = rawget(p, "proc") or p
  local args = table.pack(...)
  local co = coroutine.create(function()
    return f(table.unpack(args, 1, args.n))
  end)
  local t = task(proc, nextpid, co)
  nextpid = nextpid + 1
  board.addstop(co)
  proc.threads[#proc.threads + 1] = t
  return t.tid
end

-- A thread of the process, by its id, or nil.
local function threadof(p, tid)
  local proc = rawget(p, "proc") or p
  for _, t in ipairs(proc.threads) do
    if t.tid == tid then
      return t, proc
    end
  end
end

-- join(tid[, seconds]): waits for a thread to end, and gives what it did: true and what it returned,
-- or false and its error ("killed": cancelled); nil and ETIMEDOUT after seconds. Its record is gone
-- then (as pthread_join's). EDEADLK joining itself.
function syscalls.join(p, request, tid, seconds)
  if math.type(tid) ~= "integer" or seconds ~= nil and not istime(seconds) then
    return fail("EINVAL")
  end
  if tid == (rawget(p, "tid") or p.pid) then
    return fail("EDEADLK")
  end
  local t, proc = threadof(p, tid)
  if not t then
    return fail("ESRCH")
  end
  if t.ended then
    for i, other in ipairs(proc.threads) do
      if other == t then
        table.remove(proc.threads, i)
        break
      end
    end
    return table.unpack(t.results, 1, t.results.n)
  end
  if seconds then
    if k.now() >= deadline(request, seconds) then
      return fail("ETIMEDOUT")
    end
    p.wakeat = request.deadline
  end
  return k.BLOCK
end

-- cancel(tid): ends a thread where it is (pthread_cancel, at once: its mutexes let go); its join
-- gives false, "killed". The main thread isn't one: the process ends by exit.
function syscalls.cancel(p, request, tid)
  local t = threadof(p, tid)
  if not t then
    return fail("ESRCH")
  end
  if not t.ended then
    endthread(t, table.pack(false, "killed"))
  end
  return true
end

-- gettid(): the calling thread's id (the main thread's is the process's pid).
function syscalls.gettid(p)
  return rawget(p, "tid") or p.pid
end

-- threads(): the process's threads, {tid, state} each: running, suspended (waiting in a call), or
-- dead (ended, not yet joined): Lua's coroutine words, as OpenOS's threads used.
function syscalls.threads(p)
  local proc = rawget(p, "proc") or p
  local list = {{tid = proc.pid, state = front(proc).blocked and "suspended" or "running"}}
  for _, t in ipairs(proc.threads) do
    list[#list + 1] = {tid = t.tid, state = t.ended and "dead" or front(t).blocked and "suspended" or "running"}
  end
  return list
end

-- mutex(): a new mutex of the process, its id; lock(id[, seconds]) waits until no other thread holds
-- it and takes it (EDEADLK if this thread holds it: not recursive; nil and ETIMEDOUT after seconds);
-- unlock(id) lets it go (EPERM unless this thread holds it). A thread that ends lets its go.
function syscalls.mutex(p)
  local proc = rawget(p, "proc") or p
  local id = #proc.mutexes + 1
  proc.mutexes[id] = {}
  return id
end

function syscalls.lock(p, request, id, seconds)
  local proc = rawget(p, "proc") or p
  local mutex = proc.mutexes[id]
  if not mutex or seconds ~= nil and not istime(seconds) then
    return fail("EINVAL")
  end
  local me = threadid(p) -- (the thread that asked: its process's table for the main thread, or the thread's)
  if mutex.owner == me then
    return fail("EDEADLK")
  elseif mutex.owner == nil then
    mutex.owner = me
    return true
  end
  if seconds then
    if k.now() >= deadline(request, seconds) then
      return fail("ETIMEDOUT")
    end
    p.wakeat = request.deadline
  end
  return k.BLOCK
end

function syscalls.unlock(p, request, id)
  local proc = rawget(p, "proc") or p
  local mutex = proc.mutexes[id]
  if not mutex then
    return fail("EINVAL")
  elseif mutex.owner ~= threadid(p) then
    return fail("EPERM")
  end
  mutex.owner = nil
  return true
end

-- The processes (Linux's /proc): {pid, ppid, pgid, path, argv, state, threads} each.
function syscalls.processes()
  local list = {}
  for _, pid in ipairs(order) do
    local q = processes[pid]
    list[#list + 1] = {
      pid = q.pid, ppid = q.ppid, pgid = q.pgid, path = q.path, argv = copy(q.argv),
      state = q.zombie and "zombie" or (front(q).blocked or q.closing) and "sleeping" or "running",
      threads = 1 + #(q.threads or {}),
    }
  end
  return list
end

-- Seconds since boot (CLOCK_MONOTONIC).
function syscalls.uptime()
  return board.uptime() / TICKS_PER_SECOND
end

-- A device's label now (an entry of k.devices), nil for none: asked of the board, as it can change with no
-- program doing it (a name tag names a robot while it runs).
function k.label(device)
  local info = board.info(device.id)
  if info then
    device.label = info.label ~= "" and info.label or nil
    described[device.id].label = device.label
  end
  return device.label
end

-- A device's label (an entry of k.devices), its item's name, set by the board; "" or nil for none
-- (a device file's setLabel ioctl). EINVAL for one that can't be (too long, not printable), EPERM
-- for a device that can't have one (no home for it).
function k.setlabel(device, label)
  if label ~= nil and type(label) ~= "string" then
    return fail("EINVAL")
  end
  local ok, failure = board.setLabel(device.id, label or "")
  if not ok then -- (the host's own fault; no home for one: denied, not_labelable; else the label can't be one)
    return fail(failure.why == "fault" and "EIO" or failure.why == "denied" and failure.reason == "not_labelable" and "EPERM" or "EINVAL")
  end
  described[device.id].label = label ~= "" and label or nil
  device.label = described[device.id].label
  return true
end

-- The host's name (uname's nodename): unset until set (/etc/rc sets it from /etc/hostname), and
-- then, as asked, the first network card's address, in bus order (a name every host has, and
-- the one rsh finds it by anyway), or "localhost" with none. A name is a hostname's: letters,
-- digits, '-' and '.', at most HOST_NAME_MAX ("" unsets it).
local HOST_NAME_MAX = 64 -- Linux's
local hostname
function syscalls.gethostname()
  if hostname then
    return hostname
  end
  for _, device in ipairs(k.devices.list) do
    if device.type == "network" then
      return (device.id:gsub("^id:", ""))
    end
  end
  return "localhost"
end

function syscalls.sethostname(p, request, name)
  if type(name) ~= "string" or #name > HOST_NAME_MAX or not name:match("^[%w%-%.]*$") then
    return fail("EINVAL")
  end
  hostname = name ~= "" and name or nil
  return true
end

-- The real-time clock (the board's RTC: the world's game time), in seconds since the epoch, as
-- clock_gettime(CLOCK_REALTIME): the time files are stamped with.
function syscalls.time()
  return board.time() / TICKS_PER_SECOND
end

-- sysinfo: the memory (the board's: the RAM installed, and what the VM holds of it), in bytes,
-- and the seconds since boot.
function syscalls.sysinfo()
  local hardware = board.hardware()
  local total, used = hardware.memoryTotal or 0, hardware.memoryUsed or 0
  return {totalram = total, usedram = used, freeram = math.max(0, total - used),
    uptime = board.uptime() / TICKS_PER_SECOND, procs = #order}
end

-- nanosleep: waits 'seconds'.
function syscalls.sleep(p, request, seconds)
  if not istime(seconds) then
    return fail("EINVAL")
  end
  if k.now() >= deadline(request, seconds) then
    return true
  end
  p.wakeat = request.deadline
  return k.BLOCK
end

-- inotify() and watch(fd, path), as Linux's inotify_init and inotify_add_watch: an open file whose
-- reads are file changes, a line each, and the paths it watches (lib/modules/inotify.lua, loaded at
-- the first: until then, k.changed (tmpfs's notices) does nothing).
local inotify
function k.changed()
end

function syscalls.inotify(p)
  local fd = lowestfd(p)
  inotify = inotify or module("inotify", k, vfs)
  p.fds[fd] = hold(inotify.open())
  return fd
end

syscalls.watch = withfd(function(p, request, d, fd, file)
  local at = path(p, file)
  if d.type ~= "inotify" or not at then
    return fail("EINVAL")
  end
  return inotify.watch(d, at)
end)

-- Sockets, as Linux's: socket([type[, "inet"]]) an open file ("dgram", UDP's, or "stream", TCP's), bind(fd,
-- port), sendto(fd, data, address, port), recvfrom(fd) (data, address, port), recvmsg(fd) (and where it
-- came in: {interface, to, distance}), listen(fd[, backlog]),
-- connect(fd, address, port), accept(fd) (a new one, the peer's address and port), shutdown(fd) (no
-- more to send), and their ioctls (lib/modules/net.lua, loaded at the first). Those are the network
-- cards'; of the domain "inet", the internet's, the same calls, connect's with TLS too: connect(fd, host,
-- port[, {tls = true}]) (lib/modules/inet.lua).
local inet
function syscalls.socket(p, request, kind, domain)
  local fd = lowestfd(p)
  local family
  if domain == nil then
    net = net or module("net", k, vfs)
    family = net
  elseif domain == "inet" then
    inet = inet or module("inet", k)
    family = inet
  else
    return nil, "Address family not supported by protocol", "EAFNOSUPPORT"
  end
  local d, why, errno = family.socket(kind)
  if not d then
    return nil, why, errno
  end
  p.fds[fd] = hold(d)
  return fd
end

function syscalls.accept(p, request, fd)
  local d, why, errno = description(p, fd)
  if not d then
    return nil, why, errno
  elseif d.type ~= "socket" then
    return nil, "Socket operation on non-socket", "ENOTSOCK"
  end
  local new = lowestfd(p)
  local conn, address, port, failure = unwaiting(p, d, "EAGAIN", (d.family or net).accept(d, request))
  if conn == k.BLOCK or not conn then
    return conn, address, port, failure
  end
  p.fds[new] = hold(conn)
  return new, address, port
end

-- Calls no O_NONBLOCK touches, as Linux's take no time: what they wait for is this computer's own card.
local AT_ONCE = {bind = true, listen = true, shutdown = true}

for _, name in ipairs({"bind", "sendto", "recvfrom", "recvmsg", "listen", "connect", "shutdown"}) do
  syscalls[name] = withfd(function(p, request, d, fd, ...)
    if d.type ~= "socket" then
      return nil, "Socket operation on non-socket", "ENOTSOCK"
    end
    -- (a connect on a socket set O_NONBLOCK goes on by itself: poll's OUT, or ERR, says it's done, and
    -- connect again how it went)
    local errno = name ~= "connect" and "EAGAIN" or d.connecting and "EALREADY" or "EINPROGRESS"
    local answer = table.pack((d.family or net)[name](d, request, ...))
    if not AT_ONCE[name] then
      answer = table.pack(unwaiting(p, d, errno, table.unpack(answer, 1, answer.n)))
    end
    if name == "connect" and answer[1] ~= k.BLOCK then
      d.connecting = answer[3] == "EINPROGRESS" or answer[3] == "EALREADY"
    end
    return table.unpack(answer, 1, answer.n)
  end)
end

-- poll(fds, seconds), as poll(2): 'fds' maps each open file to the events wanted, a set of Linux's
-- names (IN: a read won't wait; PRI: something exceptional, as a device's state changing; OUT: a
-- write won't wait); the answer maps each file something happened to, to what (HUP: the other end
-- is gone; ERR; both come asked or not), waiting for one until 'seconds' pass (nil: as long as it
-- takes); empty: the time passed. Each file says what's true of it now (its events: a tty's line,
-- a pipe's data, a device's event or change); one that can't, a disk's file, always is readable and
-- writable, as on Linux. A device it waits on is listened to (its file does: k.listen). A device's file
-- may say which queues its PRI is for, {PRI = true, queues = {"actions"}} (EINVAL: one it doesn't listen to).
local ALWAYS = {HUP = true, ERR = true}

function syscalls.poll(p, request, fds, seconds)
  if type(fds) ~= "table" or seconds ~= nil and not istime(seconds) then
    return fail("EINVAL")
  end
  local ready = {}
  for fd, wanted in pairs(fds) do
    local d, why, errno = description(p, fd)
    if not d then
      return nil, why, errno
    elseif type(wanted) ~= "table" then
      return fail("EINVAL")
    end
    local state = {IN = d.read ~= nil, OUT = d.write ~= nil}
    if d.events then
      state, why, errno = d:events(wanted)
      if not state then
        return nil, why, errno
      end
    end
    for name, on in pairs(state) do
      if on and (wanted[name] or ALWAYS[name]) then
        ready[fd] = ready[fd] or {}
        ready[fd][name] = true
      end
    end
  end
  if next(ready) or seconds == nil then
    return next(ready) and ready or k.BLOCK
  end
  if k.now() >= deadline(request, seconds) then
    return ready
  end
  p.wakeat = request.deadline
  return k.BLOCK
end

-- reboot("poweroff" | "restart"), as Linux's reboot(2) with LINUX_REBOOT_CMD_POWER_OFF and
-- _RESTART: every process ends (its files closed: the disks get what was written), then the board
-- turns the machine off, or restarts it. (No halt: a CPU that stops with power on isn't a state
-- this board has; the board's power-off and restart are a program's only clean ways out.)
local REBOOT = {poweroff = "poweroff", restart = "reboot"}

function syscalls.reboot(p, request, how)
  local board_call = REBOOT[how]
  if not board_call then
    return fail("EINVAL")
  end
  kernel.respawning = false
  for _, pid in ipairs(copy(order)) do
    if processes[pid] then
      exit(processes[pid], "killed", "SIGKILL")
    end
  end
  k.output()
  board[board_call]()
end

-- Serves a process's syscall: it's answered (and runs on), or still blocked.
local function serve(p)
  local request = p.request
  if p.zombie or not request then
    return
  end
  -- (the reply is pcall's: true and the answer; a process only ever asks for what its sys holds)
  k.request = request -- (the one being served: what blocks keeps its state there, asked again: devfs's commands)
  local reply = table.pack(pcall(syscalls[request[1]], p, request, table.unpack(request, 2, request.n)))
  k.request = nil
  if not reply[1] then
    printk("sys." .. request[1] .. ": " .. tostring(reply[2])) -- a kernel bug, not the process's
    reply = table.pack(true, fail("EINVAL"))
  elseif reply[2] == k.BLOCK then
    p.blocked = true
    return
  end
  request[1] = reply -- (in its name's place: systable)
  p.blocked, p.request, p.wakeat = false, nil, nil
end

-- ---- the console and init -----------------------------------------------------------------------

-- A signal from a tty goes to its foreground process group.
local function ttysignal(t, signal)
  if t.foreground then
    signalgroup(t.foreground, signal)
  end
end

k.ttysignal = ttysignal
k.output = tty.send
console = tty.new(options.console or CONSOLE, ttysignal)
k.console = console
kernel.tty = console

vfs.mount("/", hfs(root), root)
vfs.mount("/dev", devfs, "devfs")
vfs.mount("/sys", sysfs, "sysfs")
vfs.mount("/tmp", tmpfs(), "tmpfs")

-- Disks on the bus, mounted by the kernel itself as it finds them, and unmounted as they go: a disk
-- in a slot at /mnt/<kind>/<n> (sata:1 at /mnt/sata/1), any other at /mnt/id/<its id>. (Linux's
-- kernel mounts nothing by itself: udev and udisks do it in user space, at /media/<user>/<label>.
-- mcos's kernel does it, with no daemon, at paths named by where a disk is, not its label.)
local function hotplug()
  local present, mounted = {[root] = true}, {}
  for _, mount in ipairs(vfs.mounts) do
    mounted[mount.source] = true
  end
  for _, device in ipairs(k.refreshdevices()) do
    local address = device.path or device.id
    if device.type == "storage" and address ~= root and device.id ~= root then
      present[address] = true
      if not mounted[address] then
        local _, mode = board.invoke(address, "getMode")
        if mode == "hfs" then
          local kind, name = address:match("^(%w+):(.+)$")
          vfs.mount(MOUNT_BASE .. "/" .. (kind or "id") .. "/" .. (name or address), hfs(address), address)
        end
      end
    end
  end
  for i = #vfs.mounts, 1, -1 do
    local mount = vfs.mounts[i]
    if mount.fs.type == "hfs" and not present[mount.source] then
      vfs.umount(mount.path, true) -- the disk's gone: what was open on it fails (EIO)
      k.log("mount", "", mount.path .. ": unmounted, its disk gone")
    end
  end
end

-- What joined or left the bus since the last look, taken: looked at each pass, so a program that never
-- waits keeps no device from coming and going (it costs no board call while there's none). The bus is
-- then read whole, which has them all in it.
local function busnews()
  local news = false
  while true do
    local _, event = board.read("bus", "events")
    if not event then
      break
    end
    news = true
    if event.event == "left" then
      k.left(event.id)
    end
  end
  if news then
    hotplug()
  end
  return news
end

-- init runs on the console as long as the machine does: when it ends it's started again (as
-- init respawns a getty). If it can't be started, the kernel says why and tries again later.
local retryat = nil -- when to try starting it again (ticks), while it can't be
function respawn()
  if kernel.respawning == false then
    return
  end
  local p, why = spawn(kernel, options.init or INIT, options.init and {} or INIT_ARGS, {pgid = 0})
  if not p then
    printk((options.init or INIT) .. ": " .. tostring(why))
    retryat = board.uptime() + RESPAWN_RETRY_TICKS
    return
  end
  retryat = nil
  p.respawn = true
  console.foreground, console.session = p.pgid, p.pid
end

-- The console as init's stdin, stdout and stderr (as Linux's init opens /dev/console).
local consolefile = k.ttyfile(console)
kernel.fds[0], kernel.fds[1], kernel.fds[2] = hold(consolefile), hold(consolefile), hold(consolefile)

-- ---- the scheduler ------------------------------------------------------------------------------

-- What an error that ended a task says, in the words of Lua's interpreter: never through its
-- metamethods (a __tostring), which would run on the kernel's coroutine.
local function errortext(err)
  local kind = type(err)
  return (kind == "string" or kind == "number") and tostring(err) or "(error object is a " .. kind .. " value)"
end

-- Runs a process until it traps, is stopped (input, the timer) or ends. True when its syscall was
-- answered, so it may go on: a syscall doesn't end its turn, as on Linux.
local function run(p)
  local co = p.co
  local ok, result
  running = p
  local packed
  if isfrozen(co) then
    packed = table.pack(thaw(co))
  else
    packed = table.pack(coroutine.resume(co))
  end
  running = nil
  ok, result = packed[1], packed[2]
  if p.zombie or rawget(p, "ended") then
    return -- (it ended itself: exit, or a cancel)
  end
  if isfrozen(co) then
    local trapped = p.request ~= nil -- (else it was stopped for input or by the timer: the handlers run first)
    serve(p)
    return trapped and not p.blocked
  elseif rawget(p, "on") and coroutine.status(co) == "dead" then
    -- A handler's end: its thread goes on; or its error, which ends the process, as one nothing
    -- caught does (its thread, on another stack, can't be made to raise it).
    endframe(p)
    if not ok then
      local stderr = p.fds[2]
      if stderr and stderr.write then
        stderr:write(p.path .. ": " .. p.signal .. " handler: " .. errortext(result) .. "\n")
      end
      exit(p, "exited", 1)
    end
  elseif rawget(p, "proc") and coroutine.status(co) == "dead" then
    -- A thread's end: what it returned, or its error (said on the process's stderr, as an
    -- uncaught exception in a thread is), kept for its join.
    if not ok then
      local stderr = p.fds[2]
      if stderr and stderr.write then
        stderr:write(p.path .. ": thread " .. p.tid .. ": " .. errortext(result) .. "\n")
      end
    end
    endthread(p, ok and table.pack(true, table.unpack(packed, 2, packed.n)) or table.pack(false, result))
  elseif coroutine.status(co) == "dead" then
    if ok then
      exit(p, "exited", math.type(result) == "integer" and result or 0)
    else
      local stderr = p.fds[2]
      if stderr and stderr.write then
        stderr:write(p.path .. ": " .. errortext(result) .. "\n")
      end
      k.log(p.path .. "[" .. p.pid .. "]", "", "crashed: " .. errortext(result)) -- (past ld's handler: as Linux logs a segfault)
      exit(p, "exited", 1)
    end
  end
  -- (it yielded at its top: it gave up its turn, sched_yield)
end

-- What blocked syscalls wait on, by id (a device's, or a handle): its queues by name, or true for one
-- with none, whose going is heard. The idle wait hears them, until it ends: a syscall asked again listens again.
-- Listened to only when it was just found empty: a queue left with something in it would end the wait
-- at once, for ever (a queue's interrupt stays raised till it's read); for one, k.soon.
local listening = {}
function k.listen(id, queue)
  if not queue then
    listening[id] = true
  elseif listening[id] ~= true then
    listening[id] = listening[id] or {}
    listening[id][queue] = true
  end
end

-- What's asked again, blocked, though nothing it can hear would say when: at the next tick.
local soonat
function k.soon()
  soonat = k.now() + 1
end

-- The next item of a queue only the kernel reads (the net module's frames), as k.read answers; none
-- waiting, the kernel listens for it.
function k.take(id, queue)
  local ok, item, failure = k.read(id, queue)
  if ok and item == nil then
    k.listen(id, queue)
  end
  return ok, item, failure
end

-- The kernel's log since entry 'after' (its seq; 0: all of it), oldest first, copies (syslog(2)'s
-- READ_ALL); with "clear", it's emptied (CLEAR).
function syscalls.klog(p, request, after)
  if after == "clear" then
    klog = {}
    return {}
  end
  local list = {}
  for _, entry in ipairs(klog) do
    if entry.seq > (tonumber(after) or 0) then
      list[#list + 1] = copy(entry)
    end
  end
  return list
end

local consolegone = false -- the console's device isn't there (an idle wait on it would end at once)

-- Idles (the CPU's HLT) until a device has something, or the soonest sleeper's time.
local function idle()
  local wake
  for _, pid in ipairs(order) do
    for _, t in ipairs(tasks(processes[pid])) do
      if t.blocked and t.wakeat and (not wake or t.wakeat < wake) then
        wake = t.wakeat
      end
    end
  end
  if retryat and (not wake or retryat < wake) then
    wake = retryat
  end
  if k.timer and (not wake or k.timer < wake) then
    wake = k.timer -- (a module's: the network's retries)
  end
  if soonat and (not wake or soonat < wake) then
    wake = soonat
  end
  soonat = nil
  local seconds
  if wake then
    seconds = math.max(0, wake - board.uptime()) / TICKS_PER_SECOND
  end
  local sources = {"bus", not consolegone and console.device or nil}
  for id, queues in pairs(listening) do
    if queues == true then
      sources[#sources + 1] = id
    else
      local source = {id}
      for queue in pairs(queues) do
        source[#source + 1] = queue
      end
      sources[#sources + 1] = source
    end
  end
  listening = {}
  k.output()
  local woke = board.waitForInterrupt(seconds, table.unpack(sources))
  k.idled = k.idled + 1
  if woke[console.device] and woke[console.device].missing then
    consolegone = true -- (a console= device: heard again once the bus says something came)
  end
  if woke.bus then
    consolegone = false -- (the bus's news is taken at the next pass)
  end
  for source in pairs(k.raised and woke or {}) do
    k.raised(source) -- (a module's: a network card's frames)
  end
  if retryat and board.uptime() >= retryat then
    respawn()
  end
end

console:write("\27[0m\27[2J\27[H" .. "mcos " .. VERSION .. "\n")
-- The boot's script (/etc/rc, as BSD's; inittab's sysinit), run by the shell on the console to
-- its end, before init starts: it mounts what the system needs and starts its services (rc).
local function sysinit()
  local path = options.rc or RC
  local p = vfs.stat(path) and spawn(kernel, SHELL, {path}, {pgid = 0})
  if not p then
    return respawn()
  end
  p.sysinit = true
  console.foreground = p.pgid
end

-- The command line, as Linux's log has it, and a word of it that can't be taken.
if (cmdline or "") ~= "" then
  k.log("kernel", "", "command line: " .. cmdline)
end
if options.log_entries and tonumber(options.log_entries) ~= klogsize then
  k.log("kernel", "", "log_entries: not a number of entries: " .. klogsize .. " are kept")
end
-- Why the computer last stopped (its board's record): /sys/firmware/last_shutdown's, and the log's
-- when it was an abort (a fault: what a script looks for after the next boot).
k.lastShutdown = board.lastShutdown()
if k.lastShutdown and k.lastShutdown.cause ~= "none" and k.lastShutdown.cause ~= "clean" and k.lastShutdown.cause ~= "button" then
  k.log("kernel", "", "last shutdown: " .. k.lastShutdown.cause .. (k.lastShutdown.message ~= "" and ": " .. k.lastShutdown.message or ""))
end
if not busnews() then
  hotplug()
end
sysinit()
while true do
  interrupt()
  now = nil
  busnews()
  if k.service then
    k.service() -- (a module's own work, as a kernel's softirqs: the network's timers)
  end
  local progressed = false
  for _, pid in ipairs(copy(order)) do
    local p = processes[pid]
    if p and not p.zombie and p.closing then
      if p.killed == "SIGKILL" then
        exit(p, "killed", "SIGKILL") -- (no other signal stops an exit)
        progressed = true
      elseif closing(p) or k.delivered then -- (what they wait for may have come)
        k.delivered = false
        progressed = true
      end
    elseif p and not p.zombie then
      for _, t in ipairs(tasks(p)) do
        if not p.killed and not p.zombie and t.co and not rawget(t, "ended") and front(threadid(t)) == t then
          if t.blocked then
            serve(t) -- what it waits for may have come
            if k.delivered then
              k.delivered = false
              progressed = true -- (its retry took news into others' files: they're served again before an idle)
            end
          end
          if not t.blocked and t.co and front(threadid(t)) == t then -- (not if its call was given a signal: SIGPIPE's handler first)
            -- Its turn: until it blocks or ends, input or the timer stops it, the timer went off in the
            -- kernel (Linux's need_resched, looked at as a syscall ends), a signal comes for it, or it
            -- called a device (which began a new slice: its own is over).
            board.expired() -- (one from before its turn isn't its)
            repeat
              called, now = false, nil
              local on = run(t) and not called
              interrupt()
            until not on or board.expired() or t.blocked or not t.co or p.killed or p.zombie or front(threadid(t)) ~= t
            k.output()
            progressed = true
          end
        end
      end
      if p.killed then
        exit(p, "killed", p.killed) -- (nothing, if it ended meanwhile)
        progressed = true
      end
    end
  end
  if not progressed then
    idle()
  end
end
