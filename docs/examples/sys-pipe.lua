-- Runs a command and counts the lines it prints, as `command | wc -l` does: the command writes into a pipe,
-- and this program reads the other end.
--
-- usage: lua sys-pipe.lua COMMAND [ARGUMENTS]
local sys = require("sys")
local fs = require("fs")

local path = arg[1] and fs.command(arg[1]) -- where it is: ls is /bin/ls
if not path then
  io.stderr:write("usage: sys-pipe COMMAND [ARGUMENTS]\n")
  os.exit(2)
end

local reader, writer = assert(sys.pipe())
local child = assert(sys.spawn(path, {table.unpack(arg, 2)}, {fds = {[1] = writer}})) -- its output: the pipe
sys.close(writer) -- (this program's own copy: the pipe ends once nobody can write to it)

local lines = 0
while true do
  local data = assert(sys.read(reader)) -- waits for the command to print some
  if data == "" then                    -- its end: the command has closed its output
    break
  end
  local _, count = data:gsub("\n", "")
  lines = lines + count
end
sys.close(reader)

local _, how, value = assert(sys.waitpid(child)) -- its exit status, or the signal that ended it
print(lines .. " lines, " .. how .. " " .. value)
