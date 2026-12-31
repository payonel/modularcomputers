-- Download a URL into a file, through the internet card's own methods.
--
-- The card's methods are ioctls on its file: request starts a request and gives a file for it at
-- once, a descriptor of its own, with two queues: head, one item, the status and headers, and body,
-- the bytes. Its read ioctl waits for either: the head once it has come, the body a piece at a time,
-- "" at its end. sys.close ends the request (as the program's end does).
--
-- usage: lua internet-fetch.lua URL FILE
local sys = require("sys")

local CARD = "/dev/internet0"
local PIECE = 4096 -- the most one read of the body takes

local url, path = arg[1], arg[2]
if not (url and path) then
  io.stderr:write("usage: internet-fetch URL FILE\n")
  os.exit(2)
end

local card = assert(sys.open(CARD))

local page = assert(sys.ioctl(card, "request", url))
local head, why, _, failure = sys.ioctl(page, "read", "head") -- waits until it has come, or failed
if not head then
  io.stderr:write("internet-fetch: ", why, " ", failure.reason, "\n") -- network unknown_host, timed_out...
  os.exit(1)
elseif head.status ~= 200 then
  io.stderr:write("internet-fetch: ", head.status, " ", head.message, "\n")
  os.exit(1)
end

local out = assert(io.open(path, "w"))
local size = 0
while true do
  local piece = assert(sys.ioctl(page, "read", "body", PIECE)) -- waits for some
  if piece == "" then
    break -- the end of the body
  end
  out:write(piece)
  size = size + #piece
end
out:close()
sys.close(page)
print(string.format("%s: %d bytes (%s)", path, size, head.headers["content-type"] or "no type"))
