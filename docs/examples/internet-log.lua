-- Keep the internet card's log in a file: every request any program makes through it (wget, curl, your
-- own), as it ends, every connection, as it's made or not, and every port listened on. Run it in the background with &.
--
-- The card's events are its log: a request's says its method, its URL and how it went, the status, the
-- time and the bytes it brought in its result. The card keeps its last ones, as many as its queue holds
-- (the next one's "lost" counts those that went), so a program that wants them all takes each as it
-- comes. Its event waits for one, so the program uses no time between requests.
--
-- usage: lua internet-log.lua [log]
local devices = require("devices")

local LOG = arg[1] or "/home/internet.log"

local card = assert(devices.open("internet0"))

-- What an entry is of, by its event.
local WHAT = {
  request = function(entry) return entry.method .. " " .. entry.url end,
  connect = function(entry) return "CONNECT " .. entry.host .. ":" .. entry.port end,
  listen = function(entry) return "LISTEN " .. entry.port end,
  openUdp = function(entry) return "UDP " .. entry.port end,
}

while true do
  local entry = assert(card.event()) -- waits until a request ends
  local what = WHAT[entry.event](entry)
  local how = entry.why -- (why it failed, when it did)
  if entry.ok then
    how = entry.event == "request" and entry.result.status .. " " .. entry.result.millis .. "ms " .. entry.result.bytes
      or "ok " .. entry.result.millis .. "ms"
  end
  local log = assert(io.open(LOG, "a"))
  log:write(what, " ", how, "\n")
  log:close() -- (on the disk at once)
end
