-- /blink.lua: blinks a lamp, a few times. Arguments: the face it's at, and how many times.
local face, times = ...
local card, why = sys.open("/dev/redstone0")
if not card then
  error("no redstone card: " .. why, 0)
end
for _ = 1, times do
  for _, signal in ipairs({15, 0}) do
    assert(sys.ioctl(card, "set", {[face] = {powered = signal}})) -- waits its turn, if the card is busy
    local done = assert(sys.ioctl(card, "next", "actions")) -- waits for how it went
    assert(done.ok, done.why)
    sys.sleep(0.5)
  end
end
