-- Chat on an IRC server, through a TCP connection of the internet card's: an internet socket, read and
-- written as any file. What's typed goes to the channel, /quit leaves. Port 6697 is IRC's over TLS; any
-- other is taken as plain.
--
-- usage: lua internet-irc.lua HOST PORT NICK CHANNEL
local sys = require("sys")

local TLS_PORT = 6697
local STDIN = 0

local host, port, nick, channel = arg[1], math.tointeger(tonumber(arg[2])), arg[3], arg[4]
if not (host and port and nick and channel) then
  io.stderr:write("usage: internet-irc HOST PORT NICK CHANNEL\n")
  os.exit(2)
end

local irc = assert(sys.socket("stream", "inet"))
assert(sys.connect(irc, host, port, {tls = port == TLS_PORT})) -- waits until it has, or can't

local function send(line)
  assert(sys.write(irc, line .. "\r\n"))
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
local came = "" -- the start of a line whose end hasn't come
while true do
  local ready = sys.poll({[STDIN] = {IN = true}, [irc] = {IN = true}}) -- waits for either
  if ready[irc] then
    local data, why = sys.read(irc)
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
      break
    end
    send("PRIVMSG " .. channel .. " :" .. typed)
  end
end
sys.close(irc) -- (what's still to send goes first)
