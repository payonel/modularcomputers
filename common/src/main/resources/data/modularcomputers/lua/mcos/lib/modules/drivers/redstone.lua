-- The redstone card's files in /sys: a directory a face (its holder's), in it level, the signal there
-- (read only), and powered, the signal the card puts out there (0 to 15), set by writing it.
local files = {}
for _, face in ipairs({"front", "back", "left", "right", "up", "down"}) do
  files[face .. "/level"] = {get = "get", text = function(faces) return faces[face].level end}
  files[face .. "/powered"] = {get = "get", text = function(faces) return faces[face].powered end, set = function(signal)
    return "set", {[face] = {powered = signal}}
  end}
end
return files
