-- List the terminals on the bus, with their size now and the largest each can be made:
-- lua terminal-list.lua
--
-- devices.list gives every device of a type, by its name in /dev (terminal0, terminal1...), and
-- getSize is the terminal's own method.
local devices = require("devices")

print(("%-12s %-9s %-9s %s"):format("NAME", "SIZE", "LARGEST", "LABEL"))
for _, device in ipairs(devices.list("terminal")) do
  local columns, rows, mostColumns, mostRows = assert(devices.open(device.name)).getSize()
  if columns then
    local label = devices.info(device.name).label
    print(("%-12s %-9s %-9s %s"):format(device.name, columns .. "x" .. rows,
      mostColumns .. "x" .. mostRows, label ~= "" and label or "-"))
  else
    io.stderr:write(device.name, ": ", tostring(rows), "\n")  -- (rows holds why it failed)
  end
end
