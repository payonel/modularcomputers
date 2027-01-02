-- /main.lua: the tiny kernel's first program. It starts /blink.lua, which goes on by itself, and says
-- back each line typed, until off. The computer turns off once both have ended.
sys.spawn("/blink.lua", "front", 3)
sys.write(1, "Type something. Type off to end.\n")
while true do
  sys.write(1, "> ")
  local line = sys.read(0) -- waits for a line; /blink.lua runs on meanwhile
  if line == "off" then
    return
  end
  sys.write(1, "you typed: " .. line .. "\n")
end
