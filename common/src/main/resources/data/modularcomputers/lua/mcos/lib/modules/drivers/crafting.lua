-- A crafting card's file in /sys: items, a line a slot with something in it: its number (1 to 9 the grid, 10 to
-- 25 the storage), the item and how many.
return {
  items = {get = "list", text = function(slots)
    local lines = {}
    for i, item in ipairs(slots) do
      lines[i] = item.slot .. " " .. item.name .. " " .. item.count
    end
    return table.concat(lines, "\n")
  end},
}
