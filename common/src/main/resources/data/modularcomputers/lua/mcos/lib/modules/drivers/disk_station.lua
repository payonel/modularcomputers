-- A Disk Station's files in /sys: a directory a dock, target and source, in it its disk's tier, mode (hfs or
-- raw), used and capacity (bytes) and label; each - with no disk in it.
local files = {}
for _, dock in ipairs({"target", "source"}) do
  for _, field in ipairs({"tier", "mode", "used", "capacity", "label"}) do
    files[dock .. "/" .. field] = {get = "get", text = function(state)
      return state[dock] and state[dock][field]
    end}
  end
end
return files
