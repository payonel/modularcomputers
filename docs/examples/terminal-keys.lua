-- Say each key as it goes down, repeats and comes up, Shift and Ctrl alone too, until q:
-- lua terminal-keys.lua
--
-- A terminal sends bytes. By default, as a VT100's: a letter is itself, an arrow is "\27[A", and a key
-- coming up sends nothing. A program that wants more asks for it, as on Linux's terminals, with the kitty
-- keyboard protocol: ESC [ > 27 u pushes its flags (1 + 2 + 8 + 16: every key, its repeats and releases, and
-- the text it typed), and ESC [ < u puts the keyboard back. A key is then ESC [ number ; modifiers : event ;
-- text u, where event is 1 (down, left out), 2 (repeating) or 3 (up), and text is character codes. The
-- arrows and the other keys a VT100 had end in their own letter, or ~, instead of u. The tty is raw
-- meanwhile (stty raw), to give the bytes as they come.
local sys = require("sys")

local STDIN = 0
local EVENTS = {"down", "repeat", "up"}

local saved = io.popen("stty -g"):read("l")
os.execute("stty raw -echo")
io.write("\27[>27u")
io.stdout:flush()

local quit = false
while not quit do
  local bytes = assert(sys.read(STDIN, 256)) -- waits for a key; several can come together
  for number, event, text, last in bytes:gmatch("\27%[(%d*);?%d*:?(%d*);?(%d*)([%a~])") do
    local typed = text ~= "" and " typed " .. utf8.char(tonumber(text)) or ""
    io.write(EVENTS[tonumber(event) or 1], " ", number, last, typed, "\r\n") -- (raw: a new line is \r\n)
    quit = quit or typed == " typed q"
  end
  io.stdout:flush()
end

io.write("\27[<u")
io.stdout:flush()
os.execute("stty " .. saved)
