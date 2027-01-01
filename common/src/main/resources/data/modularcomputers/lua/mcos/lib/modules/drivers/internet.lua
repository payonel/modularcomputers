-- The internet card's driver, for its /dev file: its access log, as a web server's, a line a
-- request as it ended (the card's entry, the request's end): the method, the URL, the status (or "-"
-- and why it failed: its why and its fields' values, as said), how long it took and the bytes it
-- brought, e.g.
--   GET https://example.com/ 200 143ms 1256
--   GET http://10.0.0.1/ - 2ms 0 denied private 10.0.0.1
--   GET https://slow.example/ - 30012ms 65536 network timed_out timed out
-- and a line a connection, as it connected or didn't (a proxy's log's CONNECT): its host and port, "ok"
-- (or "-" and why), how long it took:
--   CONNECT irc.libera.chat:6697 ok 210ms
--   CONNECT 10.0.0.1:22 - 2ms denied private 10.0.0.1
-- "lost n" before one when n went before it, the card's log full (as an input device's SYN_DROPPED).
-- A failure's fields, in the order its why's shape gives them (the card's: denied, network, a fault).
local FIELDS = {"reason", "condition", "part", "value", "message"}

-- A failed end as words: its why, then each field that says something.
local function said(entry)
  local words = {entry.why}
  for _, field in ipairs(FIELDS) do
    local value = entry[field]
    if value ~= nil and value ~= "" then
      words[#words + 1] = tostring(value)
    end
  end
  return table.concat(words, " ")
end

return {
  get = function(entry)
    local how = entry.ok and entry.result or entry.call.progress -- (done: its result; else how far it got)
    local lost = entry.lost and "lost " .. entry.lost .. "\n" or ""
    if entry.event == "connect" then
      local host = entry.host:find(":", 1, true) and "[" .. entry.host .. "]" or entry.host -- (an IPv6 address)
      return lost .. "CONNECT " .. host .. ":" .. entry.port .. (entry.ok and " ok " or " - ") .. how.millis .. "ms"
        .. (entry.ok and "" or " " .. said(entry)) .. "\n"
    end
    local status = entry.ok and tostring(how.status) or "-"
    return lost .. entry.method .. " " .. entry.url .. " " .. status .. " " .. how.millis .. "ms " .. how.bytes
      .. (entry.ok and "" or " " .. said(entry)) .. "\n"
  end,
}
