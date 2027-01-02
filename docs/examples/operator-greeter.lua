-- Greet whoever steps on the pressure plate at the door, and keep a visitors' log.
-- lua operator-greeter.lua &
--
-- The plate's signal comes in on a redstone card, whose event waits for the next thing that happens on it. On each step
-- the program runs a server command through the operator card's command method, whose answer says how
-- it went (successes 0: it failed) and what the command said (who was shown the greeting), which goes
-- in the log with the world's date and time.
local devices = require("devices")

local PLATE = "south"                  -- the face the plate's signal comes in on
-- The command run for each visitor: a title on the screens of the players within 5 blocks of the
-- card (a command runs at its block). The server answers "Showing new title for <player>".
local GREETING = 'title @a[distance=..5] title "Welcome home!"'
local LOG = "/home/visitors.log"

local redstone = assert(devices.open("redstone0"))
local operator = assert(devices.open("operator0"))

local was = redstone.get({PLATE})[PLATE].level > 0 -- (whether the plate is pressed)
while true do
  local change = assert(redstone.event()) -- waits until something happens on the card
  local now = was
  if change.event == "change" and change.face == PLATE then
    now = change.level > 0 -- (pressed, or let go)
  end
  if now and not was then
    local answer, why = operator.command(GREETING)
    local log = assert(io.open(LOG, "a"))
    if answer and answer.successes > 0 then
      log:write(os.date("%c"), " visitor: ", (answer.message:gsub("\n$", "")), "\n")
    else
      log:write(os.date("%c"), " greeting failed: ", tostring(answer and answer.message or why), "\n")
    end
    log:close()
  end
  was = now
end
