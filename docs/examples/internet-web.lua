-- A web server: a page saying how the computer is, for any browser that can reach this Minecraft server.
-- Each visitor has a thread of its own, so a slow one keeps nobody waiting.
--
-- usage: lua internet-web.lua PORT
local sys = require("sys")
local thread = require("thread")

local LONGEST = 8192 -- the most of a request it reads, in bytes

local port = math.tointeger(tonumber(arg[1]))
if not port then
  io.stderr:write("usage: internet-web PORT\n")
  os.exit(2)
end

local function page()
  local memory = sys.sysinfo()
  return "<!doctype html><title>" .. sys.gethostname() .. "</title>\n"
    .. "<h1>" .. sys.gethostname() .. "</h1>\n"
    .. "<p>It's " .. os.date("day %d, %H:%M") .. " here. Memory free: " .. memory.freeram // 1024 .. " KiB.</p>\n"
end

local function serve(visitor)
  local request = ""
  while not request:find("\r\n\r\n", 1, true) and #request < LONGEST do -- (an empty line ends a request's head)
    local data = sys.read(visitor) -- waits for some
    if not data or data == "" then
      break -- (it broke, or the visitor sends no more)
    end
    request = request .. data
  end
  local path = request:match("^GET (%S+) HTTP/")
  local status, body = "200 OK", nil
  if path == "/" then
    body = page()
  else
    status, body = "404 Not Found", "nothing here\n"
  end
  sys.write(visitor, "HTTP/1.1 " .. status .. "\r\nContent-Type: text/html\r\nContent-Length: " .. #body
    .. "\r\nConnection: close\r\n\r\n" .. body)
  sys.close(visitor) -- (what was written still goes)
end

local server = assert(sys.socket("stream", "inet"))
assert(sys.bind(server, port))
assert(sys.listen(server)) -- (EACCES: this Minecraft server doesn't let computers listen, or not on that port)
print("listening on port " .. port)
while true do
  local visitor, address = assert(sys.accept(server)) -- waits for the next
  print(os.date("%H:%M:%S") .. " " .. address)
  thread.create(serve, visitor)
end
