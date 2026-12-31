-- Say each key typed, as the bytes a program gets for it, until q: lua terminal-keys.lua
--
-- A terminal sends bytes, as a real one does: a letter is itself, Enter is "\r", an arrow is an escape
-- sequence ("\27[A"). There is no key code, and nothing for a key's release. The tty gives them as
-- they're typed once it's raw (stty raw): as it starts, it gives whole lines, once Enter is typed.
local sys = require("sys")

local STDIN = 0

local saved = io.popen("stty -g"):read("l")
os.execute("stty raw -echo")
repeat
  local typed = assert(sys.read(STDIN, 64)) -- waits for a key; what's typed fast can come together
  io.write(("%q"):format(typed), "\r\n")    -- (raw: a new line is written as \r\n)
  io.stdout:flush()
until typed == "q"
os.execute("stty " .. saved)
