-- An energy field card's files in /sys: state (idle, holding or moving), and in held, of what it holds (- for
-- nothing), its name, its id, and at, where it is in its computer's frame: forward, right and up.
return {
  state = {get = "get", text = function(now) return now.state end},
  ["held/name"] = {get = "get", text = function(now) return now.name end},
  ["held/id"] = {get = "get", text = function(now) return now.id end},
  ["held/at"] = {get = "get", text = function(now)
    return now.at and now.at.forward .. " " .. now.at.right .. " " .. now.at.up
  end},
}
