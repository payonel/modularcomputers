-- A disk's files in /sys: its capacity and how much of it is used, in bytes, and its mode (hfs: it serves
-- files; raw: bytes).
return {
  capacity = {get = "getCapacity"},
  used = {get = "getUsed"},
  mode = {get = "getMode"},
}
