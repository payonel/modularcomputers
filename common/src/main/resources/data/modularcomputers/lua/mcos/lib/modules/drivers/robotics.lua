-- The robotics device's files in /sys: state (what it's doing: idle, walking, turning, breaking, flying, hovering,
-- landing, falling or held), legs (whether it stands on them), pathfinding (whether it finds its way round
-- things), set by writing true or false; and places, each forward, right, up and heading, from its origin: position,
-- where it is, set by writing where that is (its origin moves to make it so: setPosition); planned, where its last
-- command left it; drift, how far it is from there.
local function place(name)
  return function(now)
    local at = now[name]
    return at and at.forward .. " " .. at.right .. " " .. at.up .. " " .. at.heading
  end
end

return {
  state = {get = "get", text = function(now) return now.state end},
  legs = {get = "get", text = function(now) return now.legs end},
  pathfinding = {get = "get", text = function(now) return now.pathfinding end, set = "setPathfinding"},
  position = {get = "get", text = place("position"), set = "setPosition"},
  planned = {get = "get", text = place("planned")},
  drift = {get = "get", text = place("drift")},
}
