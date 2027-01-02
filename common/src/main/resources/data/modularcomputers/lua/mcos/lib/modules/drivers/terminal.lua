-- A terminal's file in /sys: size, its columns and rows.
return {
  size = {get = "getSize", text = function(columns, rows) return columns .. " " .. rows end},
}
