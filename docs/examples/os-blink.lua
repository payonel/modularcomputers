-- blink.lua: a program for the tiny OS (run /blink.lua 3): blinks the redstone card's front
-- face on and off as many times as asked, then returns to the shell. It uses the board as the
-- OS does, and the OS's print.
local FACE = "front"
local HALF = 0.5 -- seconds on, and seconds off

local times = tonumber(arg[1]) or 1

-- The first redstone card on the bus.
local card
for _, device in ipairs(board.list()) do
  if device.type == "redstone" then
    card = device.address
    break
  end
end
if not card then
  print("no redstone card")
  return
end

-- Sets the face, sleeps, then reads how the set went. A result nobody reads stays in the card's
-- queue, and once that's full the card refuses the next set.
local function put(level)
  board.invoke(card, "set", {[FACE] = {powered = level}})
  board.waitForInterrupt(HALF) -- a sleep: it waits for no device
  while select(2, board.read(card, "actions")) do end
end

for i = 1, times do
  put(15)
  put(0)
  print("blink " .. i)
end
