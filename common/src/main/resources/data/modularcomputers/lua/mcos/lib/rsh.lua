-- rsh's protocol, for rsh, rshd and rcp: one TCP connection to port 514, framed both ways (a
-- frame: its kind, a byte, then its data with a 2-byte length), so a command's output, its errors
-- and how it ended stay apart on one stream. BSD's rsh used a second connection for errors and
-- never said how the command ended; this one does (as ssh does).
--
-- From rsh: REQUEST first (the command, empty for a login on a pty, then "\0", then the columns and
-- rows of rsh's terminal), then INPUT (what it reads), END (its input ended), SIZE (its terminal's
-- size changed: "columns rows"). From rshd: OUTPUT, ERRORS, EXIT ("exited 0", "killed SIGHUP"),
-- the last thing it sends. Finding a host: rsh broadcasts PROBE to UDP port 514; each rshd answers
-- HERE and its host's name ("rshd lab"), from its card's address.
local rsh = {
  PORT = 514,
  PROBE = "rsh?", HERE = "rshd",
  REQUEST = "H", INPUT = "I", END = "E", SIZE = "W",
  OUTPUT = "O", ERRORS = "R", EXIT = "X",
  CHUNK = 4096, -- the most data a frame carries (what one read gives)
  PROBE_SECONDS = 0.5, -- how long a probe listens for rshds answering, unless --scantime says
}

-- A frame of 'kind' carrying 'data'.
function rsh.frame(kind, data)
  return kind .. string.pack(">s2", data or "")
end

-- Takes a stream's bytes as they come and gives the frames whole: feed(data), then next() until it
-- gives nil (kind, data each).
function rsh.decoder()
  local held = ""
  local decoder = {}
  function decoder.feed(data)
    held = held .. data
  end
  function decoder.next()
    if #held < 3 then
      return nil
    end
    local length = string.unpack(">I2", held, 2)
    if #held < 3 + length then
      return nil
    end
    local kind, data = held:sub(1, 1), held:sub(4, 3 + length)
    held = held:sub(4 + length)
    return kind, data
  end
  return decoder
end

-- Writes a frame of each piece of 'data' (CHUNK at most) to 'fd'; false when the connection's gone.
function rsh.send(sys, fd, kind, data)
  local at = 1
  repeat
    local piece = data and data:sub(at, at + rsh.CHUNK - 1) or ""
    if not sys.write(fd, rsh.frame(kind, piece)) then
      return false
    end
    at = at + rsh.CHUNK
  until not data or at > #data
  return true
end

-- How a host is looked for, as rsh and rcp take it: --scantime SECONDS (or --scantime=SECONDS) or
-- --first at words[i], put in 'scan' ({seconds, first}). The index of the word after it; false when
-- it's neither; nil and why when its time isn't one.
function rsh.scanoption(words, i, scan)
  local word = words[i]
  if word == "--first" then
    scan.first = true
    return i + 1
  end
  local value = word:match("^%-%-scantime=(.*)$")
  if word == "--scantime" then
    i = i + 1
    value = words[i] or ""
  end
  if not value then
    return false
  end
  local seconds = tonumber(value)
  if not (seconds and seconds > 0) then
    return nil, "invalid scan time: '" .. value .. "'"
  end
  scan.seconds = seconds
  return i + 1
end

-- The address of the computer 'name' names: its card's whole id, the rshd in reach whose host is
-- named that (its hostname), or else the one whose id starts with it. Every answer that comes in
-- scan.seconds (PROBE_SECONDS) is looked at, so two that match are said; with scan.first the first
-- to match is it, by its name or its id's start, and the rest aren't waited for.
function rsh.resolve(sys, name, scan)
  name = name:gsub("^id:", ""):gsub("%*$", "")
  if name:match("^%x+%-%x+%-%x+%-%x+%-%x+$") then
    return name
  end
  local probe = assert(sys.socket())
  local ok, why = sys.sendto(probe, rsh.PROBE, "broadcast", rsh.PORT)
  if not ok then
    return nil, why
  end
  local named, prefixed, seen = {}, {}, {}
  local first = scan and scan.first
  local deadline = sys.uptime() + (scan and scan.seconds or rsh.PROBE_SECONDS)
  repeat
    local left = deadline - sys.uptime()
    if left > 0 and next(sys.poll({[probe] = {IN = true}}, left)) then
      local data, from = sys.recvfrom(probe)
      local host = data and data:match("^" .. rsh.HERE .. " (.*)$")
      if host and not seen[from] then
        seen[from] = true
        if host == name then
          named[#named + 1] = from
        elseif from:sub(1, #name) == name then
          prefixed[#prefixed + 1] = from
        end
      end
    end
  until left <= 0 or first and (named[1] or prefixed[1])
  sys.close(probe)
  local found = #named > 0 and named or prefixed -- (a name said in full wins over an id's start)
  if #found == 0 then
    return nil, "unknown host"
  elseif #found > 1 then
    table.sort(found)
    return nil, "ambiguous: " .. table.concat(found, ", ")
  end
  return found[1]
end

return rsh
