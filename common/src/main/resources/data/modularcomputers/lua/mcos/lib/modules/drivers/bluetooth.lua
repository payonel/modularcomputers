-- The Bluetooth card's files in /sys: link, the id of the board it links to, set by writing one (- or an empty
-- line: to none), and board, the id of the board it's in.
return {
  link = {get = "getLink", set = function(id)
    return "setLink", id ~= "-" and id or nil
  end},
  board = {get = "getBoard"},
}
