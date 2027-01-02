-- /init.lua: layer 1, the board. An operating system of its own (no mcos): when the lever on the
-- computer's right side flips, the lamp on its left side follows, and the screen says so. It talks
-- to the redstone card as any OS's driver does: board.list to find it, board.waitForInterrupt to
-- sleep until one of its queues has something, board.read to take it, and board.invoke to call its
-- methods (set its output). The card has two queues: events, what the world changed, and actions, how
-- each set went. board.read never waits: it answers nil when there's nothing, so the OS waits first,
-- then takes everything. The card does one action at a time, so a set given before the last one's
-- result answers false, {why = "busy", id, queue = "actions"}: the OS keeps what it wants the lamp to
-- be, and sets it once that result has come.
local LEVER = "right" -- where the lever is (a face, as the card names them)
local LAMP = "left"   -- where the lamp is
local ON = 15        -- the lamp's signal while the lever's on

local function write(text)
  board.invoke("console", "write", (text:gsub("\n", "\r\n")))
end

-- The redstone card: the first on the bus.
local card
for _, device in ipairs(board.list()) do
  if device.type == "redstone" then
    card = device.address
    break
  end
end
if not card then
  write("no redstone card\n")
  while true do
    board.waitForInterrupt() -- (nothing to do: it waits, the machine on, its message showing)
  end
end

local want, lamp = nil, 0 -- the lamp's signal wanted, and what it was last set to

write("watching the lever\n")
while true do
  local woke = board.waitForInterrupt(nil, card) -- sleeps until the card has something: {[card] = {"events"}}, say
  if woke[card].missing then -- (taken out of the computer: a wait for it would end at once, for ever)
    write("the card is gone\n")
    board.waitForInterrupt()
  end
  for _, queue in ipairs(woke[card]) do
    while true do
      local ok, item = board.read(card, queue) -- its oldest: a change {event = "change", face, level, powered, seq}, a set's result, or nil
      if not ok or not item then
        break -- (all taken: the next wait sleeps)
      end
      if item.face == LEVER then -- (its own changes come as its set's result, not a face's news)
        local on = item.level > 0
        want = on and ON or 0
        write("lever " .. (on and "on" or "off") .. "\n")
      end
    end
  end
  if want and want ~= lamp then
    local set = board.invoke(card, "set", {[LAMP] = {powered = want}})
    if set then -- (else busy: its last set's result is still to come, and this is tried again then)
      lamp = want
    end
  end
end
