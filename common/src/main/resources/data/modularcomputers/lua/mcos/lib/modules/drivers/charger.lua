-- A charging pad's files in /sys: state (charging or idle), docked (the board id of what's on it, - for
-- nothing), and its buffer and capacity, in power units.
return {
  state = {get = "get", text = function(now) return now.charging and "charging" or "idle" end},
  docked = {get = "get", text = function(now) return now.docked end},
  buffer = {get = "get", text = function(now) return now.buffer end},
  capacity = {get = "get", text = function(now) return now.capacity end},
}
