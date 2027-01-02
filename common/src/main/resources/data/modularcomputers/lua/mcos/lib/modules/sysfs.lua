-- sysfs: /sys, what each device on the bus is, its state, its settings and its methods, as small text
-- files, so a player can learn and use one from the shell. As Linux's /sys/class: a directory a kind of
-- device (its type), in it a directory a device, by the kernel's name for it (as /dev's), and in that:
--   /sys/class/robotics/robotics0/type, id, path, label     (path: its slot, or - when it's cabled; label can be written)
--   /sys/class/robotics/robotics0/state, position...        (its own, by its type's driver, lib/modules/drivers)
--   /sys/class/robotics/robotics0/methods/walk
--   /sys/class/robotics/robotics0/queues/actions/lossless, capacity, used, doc
-- A file is one value; one that can be set is set by writing it (echo 15 > .../redstone0/front/powered), any
-- other's open to write is EACCES. Each read or write is the device's own method called, which the device takes
-- or refuses (EINVAL; EIO: a fault), waiting its turn where the method does, unless the file is set O_NONBLOCK.
-- A value's read once, at an open file's first read, and again from its start (lseek 0). There being
-- nothing is -.
-- A method's file says its arguments and what it does, from the device's own description; a line written to
-- it calls it, the line's words its arguments (echo 3 > methods/walk): a number, true or false as Lua writes
-- them, a text in double quotes whole ("time set day", with \" a quote in it), any other word as it is; an
-- empty line, none. An action's result is an item of the device's queue, as ever (evtest shows it); any other
-- answer isn't kept.
-- Its queues (what its file's next ioctl names; Linux's net/eth0/queues), a directory
-- each: whether anything in it is ever dropped (true, false), the most it holds, how much of that is
-- used now, still in the device (items, or bytes), and what it's for.
-- Linux has a /sys/devices tree too, by where each device is; mcos's bus is flat, so there's only
-- the class tree. And the firmware's: the EEPROM's NVRAM, its boot variables, a file each, as
-- Linux's efivarfs, as text (Linux's are binary), and without UEFI's vendor GUID in the names (a
-- closed set, no vendors); efibootmgr changes them, through /dev/eeprom's ioctls:
--   /sys/firmware/efi/efivars/Boot0001      id:<uuid> /init.lua<tab>label<tab>options (a tab only before what there is; and "not present", off the bus)
--   /sys/firmware/efi/efivars/BootOrder     an entry's number a line, in order
--   /sys/firmware/efi/efivars/BootNext      (while it's set)
--   /sys/firmware/efi/efivars/BootCurrent   the entry booted (when one was: not by the fallback)
--   /sys/firmware/efi/efivars/ConOut        the screens the console uses, an id a line (while there's a list)
--   /sys/firmware/efi/efivars/RestoreOnPowerLoss  on or off (it powers itself back on when power returns)
-- And why the computer last stopped, as its board recorded it (a chipset's power-failure flags), a
-- value a file: an abort's cause and what it said, read after the next boot:
--   /sys/firmware/last_shutdown/cause       none, clean, button, power lost, cpu changed, ram changed,
--                                           no program, returned, crashed or unsaved
--   /sys/firmware/last_shutdown/message     what it said (a crash's error and stack)
--   /sys/firmware/last_shutdown/time        when, the world's time in seconds (as sys.time's)
-- And the computer's power, as Linux's power_supply class: a battery a bay (BAT0, BAT1...) and the
-- case's own store, the one it runs on (case, a UPS: its batteries fill it), a small file each:
--   /sys/class/power_supply/BAT0/type, status, capacity, energy_now, energy_full
--   /sys/class/power_supply/case/type, status, capacity, energy_now, energy_full, power_now, sensitivity
-- in Linux's units (percent, µWh, µW: a power unit a tick is a watt, 72000 stored units a watt-hour);
-- status Full, Charging, Discharging or Not charging (by its last reading); an infinite battery
-- has no energy, only its capacity, 100. A battery's capacity is a file to watch (inotify.lua): MODIFY as its
-- charge reaches each mark, counted from empty, the computer's sensitivity apart, in percent (the board's
-- setting, set by writing its file; Linux's has none).
-- Programs list and read it as any files.
local k, vfs = ...

local fail = vfs.fail

local fs = {type = "sysfs"}

local CLASS = "class"
local POWER = "power_supply"
local MICRO = 1000000
local UNITS_PER_WATT_HOUR = 20 * 60 * 60 -- stored power units in a watt-hour (a watt a tick, for an hour)
local SUPPLY_FILES = {"type", "status", "capacity", "energy_now", "energy_full"}
local SENSITIVITY = "sensitivity" -- the computer's: how far apart the marks are at which a battery's charge is news
local TREND_TICKS = 20 -- how far apart readings are that say a store's charging or discharging (a second)
local FIRMWARE = {"firmware", "efi", "efivars"} -- the boot variables' directory, a level each
local LAST_SHUTDOWN = "last_shutdown"
local SHUTDOWN_FILES = {"cause", "message", "time"}
local TICKS_PER_SECOND = 20
local METHODS = "methods"
local QUEUES = "queues"
local QUEUE_FILES = {"lossless", "capacity", "used", "doc"}
local ATTRIBUTES = {"type", "id", "path", "label"} -- a device's, from the kernel's view of the bus (its label asked of the board)
local LABEL = "label" -- the one of them a program sets
local NONE = "-" -- what a value that isn't there reads as
local SIZE = 4096 -- what every file's stat says, a page, as Linux's: what it holds is known by reading it
local WIDTH = 78 -- a description's lines, at most, indented
local INDENT = "    "

-- Text wrapped to WIDTH, each line indented.
local function wrap(text)
  local lines, line = {}, INDENT
  for word in text:gmatch("%S+") do
    if #line > #INDENT and #line + 1 + #word > WIDTH then
      lines[#lines + 1] = line
      line = INDENT .. word
    else
      line = line .. (#line > #INDENT and " " or "") .. word
    end
  end
  lines[#lines + 1] = line
  return table.concat(lines, "\n")
end

-- A method's text: its signature (how a doc begins: "walk(forward[, right]): ..."), then what it
-- does, wrapped and indented.
local function about(device, name)
  local doc = board.doc(device.id, name) or (name .. "()")
  local signature, says = doc:match("^([%w_]+%b())[^:]*:%s*(.*)$")
  return (signature or doc) .. "\n" .. (signature and wrap(says) .. "\n" or "")
end

local function methods(device)
  return k.methods(device) -- (what its file offers: not the kernel's own)
end

local function kind(device)
  return tostring(device.type or "device")
end

-- A line without its end.
local function chomp(line)
  return (line:gsub("\n$", ""))
end

-- A line's words as a method's arguments ({n = how many}), or nil: a quote that never ends, or more than a line.
local WORDS = {["true"] = true, ["false"] = false}
local function arguments(line)
  line = chomp(line)
  if line:find("\n", 1, true) then
    return nil
  end
  local words, at = {n = 0}, line:find("%S")
  while at do
    local word, last
    if line:sub(at, at) == '"' then
      last = at + 1
      while line:sub(last, last) ~= '"' do
        if last > #line then
          return nil
        end
        last = last + (line:sub(last, last) == "\\" and 2 or 1) -- (a \ and what it escapes)
      end
      if line:find("^%S", last + 1) then
        return nil
      end
      word = line:sub(at + 1, last - 1):gsub("\\(.)", "%1")
    else
      last = select(2, line:find("^%S+", at))
      word = line:sub(at, last)
      if WORDS[word] ~= nil then
        word = WORDS[word]
      else
        word = tonumber(word) or word
      end
    end
    words.n = words.n + 1
    words[words.n] = word
    at = line:find("%S", last + 1)
  end
  return words
end

-- A device's method called for a file ('now': it mustn't wait): true and its values; k.BLOCK; or nil, why, an errno
-- and the failure.
local function call(device, now, method, ...)
  local answer = table.pack(k.call(device, now, method, ...))
  if answer[1] then
    return table.unpack(answer, 1, answer.n)
  end
  local failure = answer[4]
  local errno = answer[3] or failure.why == "fault" and "EIO"
    or failure.why == "not_found" and failure.kind == "device" and "ENODEV" or "EINVAL"
  local _, why = fail(errno)
  return nil, why, errno, failure
end

-- A method called with a line's words, its answer dropped (a handle, closed).
local function command(device, now, method, line)
  local words = arguments(line)
  if not words then
    return fail("EINVAL")
  end
  local ok, answer, errno, failure = call(device, now, method, table.unpack(words, 1, words.n))
  if not ok then
    return nil, answer, errno, failure
  elseif type(answer) == "userdata" then
    k.invoke(answer, "close")
  end
  return ok
end

-- A device's own files, its type's driver's (lib/modules/drivers/<type>.lua), loaded when one is first looked
-- for: by path under its directory ("front/level"), each {get, text, set, line}. get: the method it's read by;
-- text: what it says, from what that answers (without one, the first thing it answers); set, for one that can
-- be written: the method the line's words are given to, or a function of its one word giving the method and
-- its arguments; line: the whole line is one argument.
local drivers = {}
local function filesof(device)
  local type = kind(device)
  drivers[type] = drivers[type] or k.driver(type) or {}
  return drivers[type]
end

-- What a driver's file is: {file = its text, write = a line written}.
local function attribute(device, about)
  local node = {file = function(now)
    local answer = table.pack(call(device, now, about.get))
    if answer[1] ~= true then
      return table.unpack(answer, 1, answer.n)
    end
    local value = answer[2]
    if about.text then
      value = about.text(table.unpack(answer, 2, answer.n))
    end
    return ((value == nil or value == "") and NONE or tostring(value)) .. "\n"
  end}
  if about.set then
    node.write = function(now, line)
      local words = about.line and {chomp(line), n = 1} or arguments(line)
      if not words then
        return fail("EINVAL")
      elseif type(about.set) == "function" and words.n > 1 then
        return fail("EINVAL") -- (a file is one value)
      elseif type(about.set) == "function" then
        return call(device, now, about.set(table.unpack(words, 1, words.n)))
      end
      return call(device, now, about.set, table.unpack(words, 1, words.n))
    end
  end
  return node
end

-- What's in a directory of a device's own files ('at': "", or "front/"), each once.
local function entriesof(device, at)
  local entries, seen = {}, {}
  for path in pairs(filesof(device)) do
    local name, more = path:sub(#at + 1):match("^([^/]+)(/?)")
    if path:sub(1, #at) == at and not seen[name] then
      seen[name] = true
      entries[#entries + 1] = {name = name, type = more == "/" and "directory" or "file"}
    end
  end
  table.sort(entries, function(a, b)
    return a.name < b.name
  end)
  return entries
end

-- The EEPROM's boot variables, by file name ("Boot0001", "BootOrder", "BootNext"), each its text.
local function efivars()
  local vars = {}
  for _, device in ipairs(k.devices.list) do
    if device.type == "eeprom" then
      local ok, boot = board.invoke(device.id, "getBoot")
      if ok and boot then
        local present = {}
        for _, other in ipairs(k.devices.list) do
          present[other.id] = true
        end
        local order = {}
        for _, entry in ipairs(boot.entries) do
          vars[string.format("Boot%04X", entry.number)] = entry.disk .. " " .. entry.path -- (tabs: a path or a label may hold spaces, never a tab)
            .. ((entry.label ~= "" or entry.options ~= "") and "\t" .. entry.label or "") .. (entry.options ~= "" and "\t" .. entry.options or "")
            .. "\n" .. (present[entry.disk] and "" or "not present\n")
        end
        for i, number in ipairs(boot.order) do
          order[i] = string.format("%04X\n", number)
        end
        vars.BootOrder = table.concat(order)
        if boot.next >= 0 then -- (-1: none; entries count from 0)
          vars.BootNext = string.format("%04X\n", boot.next)
        end
        if boot.current >= 0 then
          vars.BootCurrent = string.format("%04X\n", boot.current)
        end
        local got, restore = board.invoke(device.id, "getRestoreOnPowerLoss")
        if got then
          vars.RestoreOnPowerLoss = restore and "on\n" or "off\n"
        end
        local listed, screens = board.invoke(device.id, "getConsole")
        if listed and #screens > 0 then
          vars.ConOut = table.concat(screens, "\n") .. "\n"
        end
      end
      break
    end
  end
  return vars
end

-- Why it last stopped: the kernel's copy, read from the board once at boot (k.lastShutdown).
local function lastShutdown(parts)
  local last = k.lastShutdown or {cause = "none", message = "", time = 0}
  if #parts == 2 then
    return {dir = function()
      local entries = {}
      for i, name in ipairs(SHUTDOWN_FILES) do
        entries[i] = {name = name, type = "file"}
      end
      return entries
    end}
  elseif #parts == 3 and last[parts[3]] ~= nil then
    local value = parts[3] == "time" and math.floor(last.time / TICKS_PER_SECOND) or last[parts[3]]
    return {file = function() return tostring(value) .. "\n" end}
  end
  return nil
end

-- What a path in the firmware's tree names (parts[1] is "firmware"), or nil.
local function firmware(parts)
  if #parts == 1 then
    return {dir = function() return {{name = FIRMWARE[2], type = "directory"}, {name = LAST_SHUTDOWN, type = "directory"}} end}
  elseif parts[2] == LAST_SHUTDOWN then
    return lastShutdown(parts)
  end
  for depth = 1, math.min(#parts, #FIRMWARE) do
    if parts[depth] ~= FIRMWARE[depth] then
      return nil
    end
  end
  if #parts < #FIRMWARE then
    local below = FIRMWARE[#parts + 1]
    return {dir = function() return {{name = below, type = "directory"}} end}
  elseif #parts == #FIRMWARE then
    return {dir = function()
      local names = {}
      for name in pairs(efivars()) do
        names[#names + 1] = name
      end
      table.sort(names)
      for i, name in ipairs(names) do
        names[i] = {name = name, type = "file"}
      end
      return names
    end}
  elseif #parts == #FIRMWARE + 1 then
    local text = efivars()[parts[#parts]]
    return text and {file = function() return text end} or nil
  end
  return nil
end

-- Each power supply's last reading ({stored, at}), by name: whether it's charging or discharging.
local readings = {}

-- The computer's power supplies now, by name: {file = text} each, in Linux's units.
local function supplies()
  local power = board.power()
  local found = {}
  local function supply(name, kind, store, load)
    local files = {type = kind}
    local stored, capacity = store.stored, store.capacity
    if store.infinite then
      files.capacity, files.status = 100, "Full"
    elseif capacity > 0 then
      files.capacity = math.floor(stored * 100 / capacity + 0.5)
      files.energy_now = math.floor(stored * MICRO / UNITS_PER_WATT_HOUR + 0.5)
      files.energy_full = math.floor(capacity * MICRO / UNITS_PER_WATT_HOUR + 0.5)
      -- Its trend: against a reading at least TREND_TICKS old (a look takes several reads: a stat, an
      -- open), the last trend seen while nothing's changed since.
      local now = k.now()
      local last = readings[name]
      if not last then
        last = {stored = stored, at = now, trend = 0}
        readings[name] = last
      end
      local trend = stored ~= last.stored and stored - last.stored or last.trend
      if now - last.at >= TREND_TICKS then
        readings[name] = {stored = stored, at = now, trend = trend}
      end
      if stored >= capacity then
        files.status = "Full"
      elseif trend > 0 then
        files.status = "Charging"
      elseif trend < 0 or load and load > 0 then
        files.status = "Discharging"
      else
        files.status = "Not charging"
      end
    end
    if load then
      files.power_now = load * MICRO
    end
    found[name] = files
  end
  supply("case", "UPS", power.store, power.load)
  for _, battery in ipairs(power.batteries or {}) do
    supply("BAT" .. battery.bay, "Battery", battery.charge)
  end
  return found
end

-- What a path in the power supplies names (parts[2] is "power_supply"), or nil.
local function power(parts)
  if #parts == 2 then
    return {dir = function()
      local names = {}
      for name in pairs(supplies()) do
        names[#names + 1] = name
      end
      table.sort(names)
      for i, name in ipairs(names) do
        names[i] = {name = name, type = "directory"}
      end
      return names
    end}
  end
  local files = supplies()[parts[3]]
  if not files then
    return nil
  elseif #parts == 3 then
    return {dir = function()
      local entries = {}
      for _, name in ipairs(SUPPLY_FILES) do
        if files[name] ~= nil then
          entries[#entries + 1] = {name = name, type = "file"}
        end
      end
      if files.power_now then
        entries[#entries + 1] = {name = "power_now", type = "file"}
        entries[#entries + 1] = {name = SENSITIVITY, type = "file"}
      end
      return entries
    end}
  elseif #parts == 4 and parts[4] == SENSITIVITY and files.power_now then
    return {file = function() return tostring(board.getPowerSensitivity()) .. "\n" end, write = function(_, line)
      local words = arguments(line)
      local ok, failure = false, nil
      if words and words.n == 1 then
        ok, failure = board.setPowerSensitivity(words[1])
      end
      if not ok then
        local _, why = fail("EINVAL")
        return nil, why, "EINVAL", failure
      end
      return true
    end}
  elseif #parts == 4 and files[parts[4]] ~= nil then
    return {file = function() return tostring(files[parts[4]]) .. "\n" end}
  end
  return nil
end

-- What a path in a device's queues names (parts[4] is "queues"), or nil.
local function queues(device, parts)
  if #parts == 4 and next(device.queues) then
    return {dir = function()
      local entries = {}
      for name in pairs(device.queues) do
        entries[#entries + 1] = {name = name, type = "directory"}
      end
      table.sort(entries, function(a, b)
        return a.name < b.name
      end)
      return entries
    end}
  elseif device.queues[parts[5]] == nil then
    return nil -- (one it hasn't got, or the kernel's own)
  elseif #parts == 5 then
    return {dir = function()
      local entries = {}
      for i, name in ipairs(QUEUE_FILES) do
        entries[i] = {name = name, type = "file"}
      end
      return entries
    end}
  end
  for _, name in ipairs(QUEUE_FILES) do
    if #parts == 6 and name == parts[6] then
      return {file = function()
        local value = ((board.queues(device.id) or {})[parts[5]] or {})[name]
        return (value == nil and "-" or tostring(value)) .. "\n" -- (nil: it's gone; false is an answer)
      end}
    end
  end
  return nil
end

-- What a path names: {dir = entries()} or {file = text(now), write = a line written(now, line)}, or nil.
local function find(path)
  local parts = {}
  for part in path:gmatch("[^/]+") do
    parts[#parts + 1] = part
  end
  if #parts == 0 then
    return {dir = function() return {{name = CLASS, type = "directory"}, {name = FIRMWARE[1], type = "directory"}} end}
  elseif parts[1] == FIRMWARE[1] then
    return firmware(parts)
  elseif parts[1] ~= CLASS then
    return nil
  elseif parts[2] == POWER then
    return power(parts)
  elseif #parts == 1 then
    return {dir = function()
      local seen, entries = {[POWER] = true}, {{name = POWER, type = "directory"}}
      for _, device in ipairs(k.devices.list) do
        if not seen[kind(device)] then
          seen[kind(device)] = true
          entries[#entries + 1] = {name = kind(device), type = "directory"}
        end
      end
      return entries
    end}
  end
  if #parts == 2 then
    local entries = {}
    for _, device in ipairs(k.devices.list) do
      if kind(device) == parts[2] then
        entries[#entries + 1] = {name = device.name, type = "directory"}
      end
    end
    return #entries > 0 and {dir = function() return entries end} or nil
  end
  local device = k.devices.byname[parts[3]]
  if not device or kind(device) ~= parts[2] then
    return nil
  elseif #parts == 3 then
    return {dir = function()
      local entries = {}
      for i, attribute in ipairs(ATTRIBUTES) do
        entries[i] = {name = attribute, type = "file"}
      end
      entries[#entries + 1] = {name = METHODS, type = "directory"}
      if next(device.queues) then
        entries[#entries + 1] = {name = QUEUES, type = "directory"}
      end
      local own = entriesof(device, "")
      return table.move(own, 1, #own, #entries + 1, entries)
    end}
  elseif parts[4] == QUEUES then
    return queues(device, parts)
  elseif #parts == 4 and parts[4] == METHODS then
    return {dir = function()
      local entries = {}
      for i, name in ipairs(methods(device)) do
        entries[i] = {name = name, type = "file"}
      end
      return entries
    end}
  elseif #parts == 4 then
    for _, attribute in ipairs(ATTRIBUTES) do
      if attribute == parts[4] then
        return {file = function()
          local value = device[attribute]
          if attribute == LABEL then
            value = k.label(device)
          end
          return tostring(value or NONE) .. "\n"
        end,
          write = attribute == LABEL and function(now, line)
            return call(device, now, "setLabel", chomp(line))
          end or nil}
      end
    end
  elseif #parts == 5 and parts[4] == METHODS then
    for _, name in ipairs(methods(device)) do
      if name == parts[5] then
        return {file = function() return about(device, name) end, write = function(now, line)
          return command(device, now, name, line)
        end}
      end
    end
    return nil
  end
  local path = table.concat(parts, "/", 4)
  local own = filesof(device)[path]
  if own then
    return attribute(device, own)
  end
  local entries = entriesof(device, path .. "/")
  return #entries > 0 and {dir = function() return entries end} or nil
end

function fs:open(path, mode)
  local node = find(path)
  if not node then
    return fail("ENOENT")
  elseif node.dir then
    return fail("EISDIR")
  end
  local reads, writes = mode:find("[r+]") ~= nil, mode:find("[wa+]") ~= nil
  if writes and not node.write then
    return fail("EACCES") -- (read only)
  end
  local text, at = nil, 0
  return {
    type = "file",
    events = function(self)
      return {IN = true, OUT = writes}
    end,
    read = reads and function(self, n)
      if not text then
        local got, why, errno, failure = node.file(self.nonblock)
        if got == k.BLOCK or not got then
          return got, why, errno, failure
        end
        text = got
      end
      local chunk = text:sub(at + 1, at + n)
      at = at + #chunk
      return chunk
    end or nil,
    write = writes and function(self, line) -- (each write is one setting, or one call)
      local ok, why, errno, failure = node.write(self.nonblock, line)
      if ok == k.BLOCK or not ok then
        return ok, why, errno, failure
      end
      return #line
    end or nil,
    seek = function(self, whence, offset)
      if whence ~= "set" or offset ~= 0 then
        return fail("ESPIPE")
      end
      text, at = nil, 0
      return 0
    end,
  }
end

function fs:stat(path)
  local node = find(path)
  if not node then
    return fail("ENOENT")
  elseif node.dir then
    return {type = "directory", size = 0, modified = 0}
  end
  return {type = "file", size = SIZE, modified = 0}
end

function fs:list(path)
  local node = find(path)
  if not node then
    return fail("ENOENT")
  elseif not node.dir then
    return fail("ENOTDIR")
  end
  return node.dir()
end

function fs:mkdir()
  return fail("EPERM")
end
fs.remove, fs.rename = fs.mkdir, fs.mkdir

function fs:statfs()
  return {type = "sysfs", size = 0, used = 0}
end

return fs
