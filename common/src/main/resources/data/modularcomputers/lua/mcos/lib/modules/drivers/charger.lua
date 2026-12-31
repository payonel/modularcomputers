-- A charging pad's driver, for its /dev file (as a sysfs attribute: text, read whole). A read
-- gives what it's doing and its buffer, e.g.
--   charging 4f0c2a9e-... 26400/26400   (something on it, by its board's id)
--   idle - 1200/26400                   (nothing)
-- Its events (something docked or undocked) are its queue events' (poll's PRI, the read ioctl).
return {
  get = function(now)
    return (now.charging and "charging" or "idle") .. " " .. (now.docked ~= "" and now.docked or "-") .. " " .. now.buffer .. "/" .. now.capacity .. "\n"
  end,
}
