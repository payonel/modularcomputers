-- The GPS card's files in /sys: x, y and z, its computer's block in the world, and heading, the way its computer
-- faces, in degrees.
return {
  x = {get = "get", text = function(now) return now.x end},
  y = {get = "get", text = function(now) return now.y end},
  z = {get = "get", text = function(now) return now.z end},
  heading = {get = "get", text = function(now) return now.heading end},
}
