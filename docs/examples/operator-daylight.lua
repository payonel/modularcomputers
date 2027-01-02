-- Endless day: at dusk, set the world's time back to morning and clear the weather.
-- lua operator-daylight.lua &
--
-- The operator card's command runs a server command, as a command block would, and answers how it went:
-- how many times it succeeded, and what the server said. The world's clock is the computer's (os.date's
-- hours are the game's), so the program looks once in a while and sleeps in between.
local devices = require("devices")
local sys = require("sys")

local DUSK = 18          -- the hour (of the game's 24) after which it is time to act
local CHECK = 50         -- seconds between looks (a game hour is 50 seconds)
local COMMANDS = {"time set day", "weather clear"}

local card = assert(devices.open("operator0"))

while true do
  if os.date("*t").hour >= DUSK then
    for _, command in ipairs(COMMANDS) do
      local went = assert(card.command(command))
      if went.successes == 0 then
        io.stderr:write("daylight: ", command, ": ", went.message) -- (it ends with its own new line)
      end
    end
  end
  sys.sleep(CHECK)
end
