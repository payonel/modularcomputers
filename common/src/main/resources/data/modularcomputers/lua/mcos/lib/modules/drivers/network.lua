-- A network card's files in /sys: address (its own), strength (how far a WLAN card's signal reaches, in blocks),
-- set by writing it, and wake (the message that turns its computer on, - for none), set by writing it (an empty line:
-- none).
return {
  address = {get = "address"},
  strength = {get = "getStrength", set = "setStrength"},
  wake = {get = "getWake", line = true, set = "setWake"},
}
