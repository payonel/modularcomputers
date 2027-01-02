-- Counts primes until Enter is pressed: a program with work to do, that looks at the keyboard now and then
-- and never waits for it. It opens the terminal for itself and sets that file not to wait: a read with
-- nothing typed is EAGAIN at once.
local sys = require("sys")

local LOOK_EVERY = 500 -- numbers between two looks at the keyboard

local keys = assert(sys.open("/dev/tty", "r", {O_NONBLOCK = true}))

local function isprime(n)
  for d = 2, math.floor(math.sqrt(n)) do
    if n % d == 0 then
      return false
    end
  end
  return true
end

print("counting primes: press Enter to stop")
local n, found = 1, 0
while true do
  n = n + 1
  if isprime(n) then
    found = found + 1
  end
  if n % LOOK_EVERY == 0 then
    local line, why, errno = sys.read(keys)
    if line then
      break
    elseif errno ~= "EAGAIN" then -- (a failure, and not that nothing's typed yet)
      error(why)
    end
  end
end
print(found .. " primes up to " .. n)
