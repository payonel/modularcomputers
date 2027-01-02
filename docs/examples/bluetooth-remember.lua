-- Remember a Bluetooth link and put it back later: "save" keeps the board the card links to in a
-- file, "restore" links the card to it again (after someone relinked the card by hand, say), and
-- "clear" unlinks it.
--
--   lua bluetooth-remember.lua save | restore | clear
local devices = require("devices")
local sys = require("sys")

local SAVED = "/home/bluetooth.link"

local card = assert(devices.open("bluetooth0"))

local action = ...
if action == "save" then
  local out = assert(io.open(SAVED, "w"))
  out:write(card.getLink() or "", "\n") -- (an empty line when it links to none)
  out:close()
elseif action == "restore" then
  local saved = assert(io.open(SAVED))
  local link = saved:read("l")
  saved:close()
  assert(card.setLink(link ~= "" and link or nil))
elseif action == "clear" then
  assert(card.setLink())
else
  io.stderr:write("usage: lua bluetooth-remember.lua save|restore|clear\n")
  sys.exit(2)
end
