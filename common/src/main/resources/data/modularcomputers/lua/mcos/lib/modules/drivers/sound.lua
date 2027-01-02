-- A sound card's files in /sys: what it plays: rate (samples a second), encoding (u8, s16le or ima_adpcm),
-- channels and block (an ADPCM block's bytes); and delay, the bytes queued and not yet played.
local files = {delay = {get = "getDelay"}}
for _, field in ipairs({"rate", "encoding", "channels", "block"}) do
  files[field] = {get = "getFormat", text = function(format) return format[field] end}
end
return files
