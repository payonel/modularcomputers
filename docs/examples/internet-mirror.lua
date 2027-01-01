-- Mirror a list of files from a web server into a folder, several downloads at once.
--
-- A card has only so many requests open at once (a server setting); this keeps 2, a thread each. A
-- thread takes the next name from the list, downloads it and goes on to the next: what it waits for (the
-- answer, the next piece of the body) holds up only itself. A download whose body is full of unread
-- bytes waits for the program, so nothing is lost however slowly it goes.
--
-- usage: lua internet-mirror.lua BASE-URL FOLDER NAME...
local http = require("http")
local thread = require("thread")

local OPEN = 2 -- downloads at once: no more than the server lets a card have (a setting)

local base, folder = arg[1], arg[2]
local names = table.move(arg, 3, #arg, 1, {}) -- the names still to download
if not (base and folder and names[1]) then
  io.stderr:write("usage: internet-mirror BASE-URL FOLDER NAME...\n")
  os.exit(2)
end
base = base:gsub("/*$", "/")

-- Downloads one file: true, or false and why.
local function download(name)
  local head, body = http.request(base .. name)
  if not head then
    return false, body
  elseif head.status ~= 200 then
    body:close()
    return false, head.status .. " " .. head.message
  end
  local out = assert(io.open(folder .. "/" .. name, "w"))
  local piece, why
  repeat
    piece, why = body:read()
    out:write(piece or "")
  until not piece or piece == ""
  out:close()
  body:close()
  return piece ~= nil, why
end

local failed = 0
local threads = {}
for i = 1, OPEN do
  threads[i] = thread.create(function()
    while names[1] do
      local name = table.remove(names, 1)
      local ok, why = download(name)
      if not ok then
        io.stderr:write(name, ": ", why, "\n")
        failed = failed + 1
      end
    end
  end)
end
for _, each in ipairs(threads) do
  each:join()
end
os.exit(failed == 0 and 0 or 1)
