-- The robotic piston's driver, for its /dev file: its results as lines, one a move: the
-- method, then ok or failed and why ("push ok", "retract failed stopped"), as the move
-- ended (once its arm has moved); a blocked one's block and face follow,
-- the block's name - when none is named (its name "") ("push failed blocked minecraft:obsidian east", "push failed
-- blocked - up").
return {
  get = function(event)
    if event.ok then
      return event.event .. " ok\n"
    end
    local line = event.event .. " failed " .. tostring(event.why)
    if event.why == "blocked" then
      line = line .. " " .. (event.name ~= "" and event.name or "-") .. " " .. tostring(event.face)
    end
    return line .. "\n"
  end,
}
