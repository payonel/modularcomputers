-- Download a URL into a file, with the http library that wget and curl use.
--
-- http.request waits for the answer, and gives its status, message and headers, and a reader for its
-- body, whose read waits for the next piece and gives "" at its end.
--
-- usage: lua internet-fetch.lua URL FILE
local http = require("http")

local url, path = arg[1], arg[2]
if not (url and path) then
  io.stderr:write("usage: internet-fetch URL FILE\n")
  os.exit(2)
end

local head, body = http.request(url)
if not head then
  io.stderr:write("internet-fetch: ", body, "\n") -- (why: network unknown_host..., timed_out...)
  os.exit(1)
elseif head.status ~= 200 then
  io.stderr:write("internet-fetch: ", head.status, " ", head.message, "\n")
  os.exit(1)
end

local out = assert(io.open(path, "w"))
local size = 0
repeat
  local piece = assert(body:read())
  out:write(piece)
  size = size + #piece
until piece == ""
out:close()
body:close()
print(string.format("%s: %d bytes (%s)", path, size, head.headers["content-type"] or "no type"))
