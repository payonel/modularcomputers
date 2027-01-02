---
title: Weather Sensor
section: Devices
order: 140
---

A weather sensor tells the weather where its block is, and reports when it changes.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `weather` |
| Address | An expansion slot path such as `exp:0`, or a hub's |
| Queues | `events` (lossy) |
| Power | Nothing to speak of; it works while a running computer powers it |
| Info | `kind` (`weather_sensor`) |

</div>

The weather is one of `clear`, `rain`, `snow` or `thunder`. It is worked out for the sensor's block
from the world's weather and the biome there: a block in a desert reads `clear` even
while it rains elsewhere, and a cold biome reads `snow`. The sensor does not need to see the sky.

## In mcos

With the [devices library](/mcos/devices-library/):

```lua
local devices = require("devices")
local sensor = assert(devices.open("weather0"))  -- (weather1 for the next)
print(sensor.getWeather())    -- "clear", "rain", "snow" or "thunder"
print(sensor.event().new)      -- the weather after the next change, waiting for it
```

From the shell, the weather now is a file in [`/sys`](/mcos/dev/#sys-the-devices-as-text), and `evtest` prints each change:

```sh
cat /sys/class/weather/weather0/weather
```

The first look at the weather is not a change. Each file open on the sensor is given every change from its opening on.
Its methods are `/dev/weather0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints each change of the weather, what it was and what it is now, until Ctrl+C:

```
$ evtest weather0
Device: weather0, type weather, id:c3a9410d-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=change new=rain old=clear
```

The fields are the ones in [Events](#events).
The weather when it starts isn't a change, so nothing is printed for it.

## Methods

### getWeather() → string

The weather now: `clear`, `rain`, `snow` or `thunder`. `clear` before its first look.

## Events

Each change waits in its one [queue](/concepts/queues/), `events`: at the board,
`board.read(sensor, "events")`.

| Field | Value |
|---|---|
| `seq` | its number, growing |
| `event` | `"change"` |
| `old` | the weather before |
| `new` | the weather now |
| `lost` | present when events were dropped before this one was read: how many |

The queue is lossy: when it's full the oldest goes. Events are kept across a save, and the weather the sensor saw last is kept too, so
a load is not a change. Events are dropped while no program runs.

## Examples

Run these with `lua name.lua &`, from a computer with a weather sensor. For why they loop without
yielding, see [Writing programs](/mcos/programs/).

### Print each change

```lua
local sensor = assert(require("devices").open("weather0"))
while true do
  print("the weather is now " .. sensor.event().new)  -- waits for the next change
end
```

### A weather diary

```lua
{% include weather-log.lua %}
```
[Download weather-log.lua](/examples/weather-log.lua)

### A roof that closes in the rain

```lua
{% include weather-roof.lua %}
```
[Download weather-roof.lua](/examples/weather-roof.lua)

It needs a [redstone card](/devices/redstone-card/) in the same computer, and a sticky piston on
its top face. `getWeather` gives the weather at the start, so a program started in the rain closes
the roof at once.
