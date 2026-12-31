-- Mirror a list of files from a web server into a folder, several downloads at once.
--
-- A card has only so many requests open at once (a server setting); this keeps 4. Each is started
-- with the request method, which gives a file for it; then one loop waits with sys.poll for any of
-- them to have something (PRI), and reads one thing from each that has: its head first (its status and
-- headers), then its body a piece at a time ("": its end). A download whose body is full of unread
-- bytes waits for the program, so nothing is lost however slowly it goes.
--
-- usage: lua internet-mirror.lua BASE-URL FOLDER NAME...
local sys = require("sys")

local CARD = "/dev/internet0"
local OPEN = 4 -- requests open at once: no more than the server lets a card have (a setting)
local PIECE = 4096 -- the most one read of a body takes

local base, folder = arg[1], arg[2]
local queue = table.move(arg, 3, #arg, 1, {}) -- the names still to start
if not (base and folder and queue[1]) then
  io.stderr:write("usage: internet-mirror BASE-URL FOLDER NAME...\n")
  os.exit(2)
end
base = base:gsub("/*$", "/")

local card = assert(sys.open(CARD))
local open = {} -- each request's descriptor, to {name, out (its file, once the head came)}
local opened = 0 -- how many
local failed = 0

-- Starts requests from the queue while there's room.
local function start()
  while queue[1] and opened < OPEN do
    local name = table.remove(queue, 1)
    local page, why, _, failure = sys.ioctl(card, "request", base .. name)
    if page then
      open[page], opened = {name = name}, opened + 1
    else
      io.stderr:write(name, ": ", why, " ", failure and (failure.reason or failure.of or failure.expected) or "", "\n")
      failed = failed + 1
    end
  end
end

-- Ends a download: closes its request and its file.
local function finish(page, why)
  local download = open[page]
  open[page], opened = nil, opened - 1
  sys.close(page)
  if download.out then
    download.out:close()
  end
  if why then
    io.stderr:write(download.name, ": ", why, "\n")
    failed = failed + 1
  end
end

-- Reads the one thing a download was found to have: true when it's done (or failed, and why).
local function step(page, download)
  if not download.out then
    local head, why = sys.ioctl(page, "read", "head")
    if not head then
      return true, why
    elseif head.status ~= 200 then
      return true, head.status .. " " .. head.message
    end
    download.out = assert(io.open(folder .. "/" .. download.name, "w"))
    return false
  end
  local piece, why = sys.ioctl(page, "read", "body", PIECE)
  if not piece then
    return true, why
  elseif piece == "" then
    return true
  end
  download.out:write(piece)
  return false
end

start()
while opened > 0 do
  local waiting = {}
  for page in pairs(open) do
    waiting[page] = {PRI = true}
  end
  for page in pairs(sys.poll(waiting)) do -- (it blocks until one has something)
    local done, why = step(page, open[page])
    if done then
      finish(page, why)
    end
  end
  start()
end
sys.close(card)
os.exit(failed == 0 and 0 or 1)
