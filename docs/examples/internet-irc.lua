-- Chat on an IRC server, through a raw TCP connection of the internet card's.
--
-- connect gives a file for the connection at once, a descriptor of its own, with three queues: actions
-- says how connecting went (and its close), data is what comes, and events says when there's room to
-- write again. What's typed goes to the channel, /quit leaves. Port 6697 is IRC's over TLS; any other
-- is taken as plain.
--
-- usage: lua internet-irc.lua HOST PORT NICK CHANNEL
local sys = require("sys")

local CARD = "/dev/internet0"
local TLS_PORT = 6697
local STDIN = 0

local host, port, nick, channel = arg[1], math.tointeger(tonumber(arg[2])), arg[3], arg[4]
if not (host and port and nick and channel) then
  io.stderr:write("usage: internet-irc HOST PORT NICK CHANNEL\n")
  os.exit(2)
end

local card = assert(sys.open(CARD))
local irc = assert(sys.ioctl(card, "connect", host, port, port == TLS_PORT))
sys.poll({[irc] = {PRI = "actions"}}) -- waits until it has, or couldn't
local connected = assert(sys.ioctl(irc, "read", "actions"))
if not connected.ok then
  io.stderr:write("internet-irc: ", connected.why, " ", connected.reason or "", "\n") -- network connection_refused...
  os.exit(1)
end

-- Sends a line, all of it: a write takes what there's room for.
local function send(line)
  local data = line .. "\r\n"
  while true do
    data = data:sub(assert(sys.ioctl(irc, "write", data)) + 1)
    if data == "" then
      return
    end
    sys.poll({[irc] = {PRI = "events"}}) -- full: waits until there's room again
    assert(sys.ioctl(irc, "read", "events"))
  end
end

-- A line from the server: its pings answered, what's said shown as <nick> text, the rest as it is.
local function hear(line)
  local ping = line:match("^PING (.*)")
  if ping then
    return send("PONG " .. ping)
  end
  local who, text = line:match("^:([^!]+)%S* PRIVMSG %S+ :(.*)")
  print(who and "<" .. who .. "> " .. text or line)
  if line:match("^%S+ 001 ") then -- (welcome: now it can join)
    send("JOIN " .. channel)
  end
end

send("NICK " .. nick)
send("USER " .. nick .. " 0 * :" .. nick)
assert(sys.ioctl(irc, "listen", "data")) -- (what poll tells of: not its room to write)
local came = "" -- the start of a line whose end hasn't come
local open = true
while open do
  local ready = sys.poll({[STDIN] = {IN = true}, [irc] = {PRI = true}}) -- waits for either
  if ready[irc] then
    local data, why = sys.ioctl(irc, "read", "data")
    if not data or data == "" then -- it broke, or the server closed it
      print("disconnected" .. (why and ": " .. why or ""))
      break
    end
    came = came .. data
    came = came:gsub("([^\r\n]*)\r?\n", function(line)
      hear(line)
      return ""
    end)
  end
  if ready[STDIN] then
    local typed = sys.read(STDIN):gsub("\n$", "")
    if typed == "/quit" or typed == "" then -- (or ^D)
      send("QUIT")
      open = false
    else
      send("PRIVMSG " .. channel .. " :" .. typed)
    end
  end
end
sys.close(irc) -- (what's still to send goes first)
