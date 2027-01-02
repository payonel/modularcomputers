-- /init.lua: a tiny kernel. Programs run side by side, each a process of its own, and reach the
-- computer only through system calls: sys.open, read, write, close, ioctl, fcntl, sleep, spawn, exit.
-- A device is a file (/dev/redstone0), and its methods are the file's ioctls. The board never waits;
-- here a system call does, its process alone, until what it waits for has come. It starts /main.lua,
-- and turns the computer off once every process has ended.
local disk = ... -- the boot disk's address: what the bootloader passes

local READ_SIZE = 4096 -- bytes a file read asks for at a time
local TICKS_PER_SECOND = 20 -- the board counts time in game ticks
local KEPT = 32 -- items kept of a queue that no program has asked for

-- ---- waiting -------------------------------------------------------------------------------------

local BLOCK = {} -- a system call's answer: not yet, ask me again
local listening = {} -- what the processes waiting now wait for: {id, queue} each
local wakeat = nil -- when the first sleeping one wakes, in ticks

local function listen(id, queue)
  listening[#listening + 1] = {id, queue}
  return BLOCK
end

-- ---- the console: a driver -----------------------------------------------------------------------

local console = {lines = {}, line = ""}

function console.write(p, text)
  board.invoke("console", "write", (tostring(text):gsub("\n", "\r\n")))
  return #tostring(text)
end

-- Takes what's been typed: echoed, and made into lines.
function console.pump()
  local _, keys = board.read("console", "data")
  for key in (keys or ""):gmatch(".") do
    if key == "\r" then
      console.write(nil, "\n")
      console.lines[#console.lines + 1], console.line = console.line, ""
    elseif key == "\127" and #console.line > 0 then
      console.line = console.line:sub(1, -2)
      console.write(nil, "\b \b")
    elseif key:byte() >= 32 and key ~= "\127" then
      console.line = console.line .. key
      console.write(nil, key)
    end
  end
end

function console.read()
  return table.remove(console.lines, 1) or BLOCK -- (the kernel always waits for the console)
end

-- ---- devices: a driver for them all --------------------------------------------------------------

local kept = {} -- what was taken from the devices' queues and not asked for yet, by id and queue

-- Takes all a queue has, and says how many items came. Its interrupt is off then: the next is news.
local function take(id, queue)
  local items = kept[id .. " " .. queue] or {}
  kept[id .. " " .. queue] = items
  local count = 0
  while true do
    local ok, item = board.read(id, queue)
    if not ok or item == nil then
      return items, count
    end
    count = count + 1
    items[#items + 1] = item
    if #items > KEPT then
      table.remove(items, 1)
    end
  end
end

-- A device as an open file. Its ioctls are its methods, and one of the kernel's: next(queue), its next item.
local function devicefile(id)
  return {
    ioctl = function(p, method, ...)
      if method == "next" then
        local queue = ...
        local items = take(id, queue)
        if items[1] then
          return table.remove(items, 1)
        elseif not (board.queues(id) or {})[queue] then
          return nil, "ENODEV" -- (no such queue, or the device is gone)
        end
        return listen(id, queue)
      end
      while true do
        local answer = table.pack(board.invoke(id, method, ...))
        local failure = answer[2]
        if answer[1] then
          return table.unpack(answer, 2, answer.n)
        elseif failure.why ~= "busy" and failure.why ~= "held" then
          return nil, failure.why
        end
        -- Busy: the refusal says whose queue has news when it's free. Nothing there yet? Wait for it.
        local _, came = take(failure.id, failure.queue)
        if came == 0 then
          return listen(failure.id, failure.queue)
        end
      end
    end,
  }
end

-- The id of the device a name stands for: redstone0 is the first redstone card on the bus.
local function find(name)
  local counts = {}
  for _, device in ipairs(board.list()) do
    local n = counts[device.type] or 0
    counts[device.type] = n + 1
    if device.type .. n == name then
      return device.id
    end
  end
end

-- ---- the disk: a driver --------------------------------------------------------------------------

-- A file on the boot disk, open to read; or nil and why.
local function diskfile(path)
  local ok, handle = board.invoke(disk, "open", path)
  if not ok then
    return nil, handle.why
  end
  return {
    read = function()
      local _, chunk = board.invoke(handle, "read", READ_SIZE)
      return type(chunk) == "string" and chunk or "" -- ("": the end)
    end,
    close = function()
      board.invoke(handle, "close")
    end,
  }
end

-- ---- processes -----------------------------------------------------------------------------------

local processes = {}
local running = nil -- the process running now; nil while the kernel is
local sys = {} -- what programs call (made below, from the system calls)

-- What a program can use: Lua's own, and sys. Never board: only the kernel's drivers touch that.
local LUA = {"assert", "error", "ipairs", "pairs", "pcall", "select", "tonumber", "tostring", "type",
  "coroutine", "math", "string", "table"}

local function spawn(path, ...)
  local file, why = diskfile(path)
  if not file then
    return nil, why
  end
  local text = ""
  repeat
    local chunk = file.read()
    text = text .. chunk
  until chunk == ""
  file.close()
  local globals = {sys = sys}
  for _, name in ipairs(LUA) do
    globals[name] = _G[name]
  end
  local program, wrong = load(text, "=" .. path, "t", globals)
  if not program then
    return nil, wrong
  end
  local p = {path = path, args = table.pack(...), files = {[0] = console, [1] = console}}
  p.co = coroutine.create(program)
  board.addstop(p.co) -- (a trap, or the timer, in it gives the kernel control)
  processes[#processes + 1] = p
  return true
end

-- ---- system calls --------------------------------------------------------------------------------

local syscalls = {}

function syscalls.open(p, path)
  local name = path:match("^/dev/(.+)$")
  local file, why
  if name == "console" then
    file = {read = console.read, write = console.write}
  elseif name then
    local id = find(name)
    file, why = id and devicefile(id), "ENOENT"
  else
    file, why = diskfile(path)
  end
  if not file then
    return nil, why
  end
  local fd = #p.files + 1
  p.files[fd] = file
  return fd
end

-- read, write and ioctl are the open file's own. One that would wait fails instead, on a file set not to.
for _, name in ipairs({"read", "write", "ioctl"}) do
  syscalls[name] = function(p, fd, ...)
    local file = p.files[fd]
    if not file then
      return nil, "EBADF"
    elseif not file[name] then
      return nil, "EINVAL"
    end
    local answer = table.pack(file[name](p, ...))
    if answer[1] == BLOCK and file.nonblock then
      return nil, "EAGAIN"
    end
    return table.unpack(answer, 1, answer.n)
  end
end

function syscalls.fcntl(p, fd, command, flags)
  if not p.files[fd] or command ~= "F_SETFL" then
    return nil, "EINVAL"
  end
  p.files[fd].nonblock = flags.O_NONBLOCK == true
  return true
end

function syscalls.close(p, fd)
  local file = p.files[fd]
  p.files[fd] = false -- (its number isn't used again: a tiny kernel)
  if file and file.close then
    file.close()
  end
  return true
end

function syscalls.sleep(p, seconds)
  p.wakeat = p.wakeat or board.uptime() + seconds * TICKS_PER_SECOND -- (asked again, it's the same sleep)
  if board.uptime() >= p.wakeat then
    p.wakeat = nil
    return true
  end
  wakeat = math.min(wakeat or p.wakeat, p.wakeat)
  return BLOCK
end

function syscalls.spawn(p, path, ...)
  return spawn(path, ...)
end

function syscalls.exit(p)
  p.over = true
end

-- The program's side of each: leave the request where the kernel finds it, trap, and give the reply.
for name in pairs(syscalls) do
  sys[name] = function(...)
    local me = running
    me.request = table.pack(name, ...)
    board.trap() -- stops here; the kernel goes on below, in run, and comes back when there's a reply
    return table.unpack(me.reply, 1, me.reply.n)
  end
end

-- ---- the scheduler -------------------------------------------------------------------------------

-- Does what a process asked for: it has its reply, or it's blocked, and is asked for again later.
local function serve(p)
  local request = p.request
  local reply = table.pack(pcall(syscalls[request[1]], p, table.unpack(request, 2, request.n)))
  if not reply[1] then
    reply = table.pack(true, nil, "EINVAL") -- (an argument that made no sense: the program's mistake, not the kernel's end)
  end
  p.blocked = reply[2] == BLOCK
  if not p.blocked then
    p.request, p.reply = nil, table.pack(table.unpack(reply, 2, reply.n))
  end
end

-- Runs a process until it traps, its slice of time is spent, or it ends.
local function run(p)
  running = p
  local ok, why
  if debug.isfrozen(p.co) then
    ok, why = debug.thaw(p.co) -- (on from where it was stopped)
  else
    ok, why = coroutine.resume(p.co, table.unpack(p.args, 1, p.args.n))
  end
  running = nil
  if debug.isfrozen(p.co) then
    if p.request then
      serve(p) -- (none: it was stopped as its slice was spent, and goes on at its next turn)
    end
  elseif coroutine.status(p.co) == "dead" then
    p.over = true
    if not ok then
      console.write(nil, p.path .. ": " .. tostring(why) .. "\n")
    end
  end
end

assert(spawn("/main.lua"))
while #processes > 0 do
  listening, wakeat = {}, nil
  console.pump()
  local ran = false
  for i = #processes, 1, -1 do
    local p = processes[i]
    if p.blocked then
      serve(p) -- what it waits for may have come
    end
    if not p.blocked and not p.over then
      run(p)
      ran = true
    end
    if p.over then
      board.removestop(p.co)
      table.remove(processes, i)
    end
  end
  if not ran then -- everybody waits: so does the computer, for the first thing any of them waits for
    local seconds = wakeat and math.max(0, wakeat - board.uptime()) / TICKS_PER_SECOND
    board.waitForInterrupt(seconds, "console", table.unpack(listening))
  end
end
board.poweroff()
