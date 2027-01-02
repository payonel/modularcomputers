-- Copies a file with the kernel's own calls: open, read, write, close. What cp does, without its options.
--
-- usage: lua sys-copy.lua FROM TO
local sys = require("sys")

local from, to = arg[1], arg[2]
if not (from and to) then
  io.stderr:write("usage: sys-copy FROM TO\n")
  os.exit(2)
end

-- Every call says what went wrong the same way: nil, words, and the errno's name.
local function check(result, why, errno)
  if result == nil then
    io.stderr:write("sys-copy: " .. why .. " (" .. errno .. ")\n")
    os.exit(1)
  end
  return result
end

local input = check(sys.open(from))       -- to read
local output = check(sys.open(to, "w"))   -- to write: made, or emptied
local total = 0
while true do
  local data = check(sys.read(input))     -- what the next read gives, 4096 bytes at most
  if data == "" then                      -- the end of the file
    break
  end
  total = total + check(sys.write(output, data))
end
sys.close(input)
check(sys.close(output))                  -- the disk has it once this is done, or it says why not
print(total .. " bytes")
