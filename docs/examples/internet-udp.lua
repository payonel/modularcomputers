-- Asks a network time server what time it is in the real world: one datagram there, one back (SNTP).
--
-- usage: lua internet-udp.lua HOST [PORT]
local sys = require("sys")

local NTP = 123
local SECONDS_1900_TO_1970 = 2208988800
local PATIENCE = 2 -- seconds to wait for an answer: a datagram may be lost, and nobody says so
local TRIES = 3

local host, port = arg[1], math.tointeger(tonumber(arg[2])) or NTP
if not host then
  io.stderr:write("usage: internet-udp HOST [PORT]\n")
  os.exit(2)
end

local socket = assert(sys.socket("dgram", "inet"))
local question = "\x1b" .. ("\0"):rep(47) -- version 3, a client's
for _ = 1, TRIES do
  assert(sys.sendto(socket, question, host, port))
  local ready = sys.poll({[socket] = {IN = true}}, PATIENCE)
  if ready[socket] then
    local answer, from = assert(sys.recvfrom(socket))
    if #answer >= 44 then
      local seconds = string.unpack(">I4", answer, 41) - SECONDS_1900_TO_1970
      print(string.format("%s says it's %02d:%02d:%02d UTC", from, seconds // 3600 % 24, seconds // 60 % 60, seconds % 60))
      os.exit(0)
    end
  end
end
io.stderr:write("no answer\n")
os.exit(1)
