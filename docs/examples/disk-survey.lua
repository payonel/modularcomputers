-- Survey every disk on the bus: its format, how full it is, and what's at its root, asked of each
-- disk directly, mounted or not.
--
-- usage: lua disk-survey.lua
--
-- The disks' methods getMode, getCapacity and getUsed work on any disk; list and stat on an hfs one (a
-- raw disk refuses them: it has no files). Paths given to them are the disk's own, from its root,
-- whatever mcos mounts it as.
local devices = require("devices")

local KIB = 1024

-- One disk's lines.
local function survey(name)
  local disk, why = devices.open(name)
  if not disk then
    return name .. ": " .. why .. "\n"
  end
  local info = devices.info(disk)
  local mode, capacity, used = assert(disk.getMode()), assert(disk.getCapacity()), assert(disk.getUsed())
  local lines = {string.format("%s %s %s %d/%d KiB used%s", name, info.path ~= "" and info.path or info.id, mode,
    used // KIB, capacity // KIB, info.label ~= "" and (" \"" .. info.label .. "\"") or "")}
  if mode == "hfs" then
    for _, entry in ipairs(assert(disk.list("/", true))) do
      local stat = disk.stat("/" .. entry.name, true) -- (true: a link itself)
      if entry.type == "directory" then
        lines[#lines + 1] = "  " .. entry.name .. "/"
      elseif entry.type == "link" then
        lines[#lines + 1] = "  " .. entry.name .. " -> " .. stat.target
      else
        lines[#lines + 1] = string.format("  %s %d", entry.name, stat.size)
      end
    end
  end
  devices.close(disk)
  return table.concat(lines, "\n") .. "\n"
end

for _, device in ipairs(devices.list("storage")) do
  io.write(survey(device.name))
end
