-- A disk duplicator: each disk put in the station's target slot is made ready on its own, a copy of
-- the source disk when there is one, else a fresh mcos install, and the work is logged.
--
-- usage: lua disk-station-duplicator.lua [station [log]] &
--   station  the station's name in /dev (default diskstation0)
--   log      where to log each disk done (default /home/duplicator.log)
--
-- The station raises no interrupt when a disk goes in, so the program looks at its slots every POLL
-- seconds ("get", its method), sleeping in between (sys.sleep blocks: it uses no time). A disk is
-- done once, when it appears in the target slot; take it out and put in the next.
local sys = require("sys")
local devices = require("devices")

local POLL = 1 -- seconds between looks at the slots

local name, logname = ...
logname = logname or "/home/duplicator.log"

local station = assert(devices.open(name or "diskstation0"))

local function log(line)
  local out = assert(io.open(logname, "a"))
  out:write(os.date("%T "), line, "\n")
  out:close()
end

-- Gives the station an action and waits for its result: true, or nil and why.
local function run(action)
  local number, why = station[action]()
  if not number then
    return nil, why -- (refused: no power, or a source that doesn't fit)
  end
  local done
  repeat
    done = station.next("actions")
  until done.action == number
  return done.ok or nil, done.why
end

local waiting = true -- the target slot was empty at the last look (a disk in at the start is done)
while true do
  local slots = station.get()
  if slots and slots.target and waiting then
    local action = slots.source and "clone" or "install"
    local ok, why = run(action)
    if ok then
      local disk = assert(station.get()).target
      log(string.format("%s: done, tier %d %s, %d bytes used", action, disk.tier, disk.mode, disk.used))
    else
      log(action .. ": failed: " .. tostring(why))
    end
  end
  waiting = not (slots and slots.target)
  sys.sleep(POLL)
end
