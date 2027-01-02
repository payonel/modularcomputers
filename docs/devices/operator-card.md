---
title: Operator Card
section: Devices
order: 110
---

An operator card runs server commands, as a command block does. It exists in creative mode only.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `operator` |
| Address | An expansion slot path such as `exp:0`, or a hub's |
| Availability | Creative only |
| Queues | `events` (its log; lossy) |
| Info | `kind` (`operator`) |

</div>

The card runs a command at its own block (in a [case](/hardware/case/), or in an
[expansion hub](/hardware/expansion-hub/), at the hub), with a command block's permission: `time`,
`weather`, `give`, `title` and the like (a game master's), but not `op` or `stop`. Its commands come
from "Operator Card", and each command is logged on the server, so its admins see what ran. It
returns how the command went and what it said. What a command says goes back to the program, not to
any player.

## In mcos

With the [devices library](/mcos/devices-library/):

```lua
local devices = require("devices")
local card = assert(devices.open("operator0"))  -- (operator1 for the next card)
local went = assert(card.command("time set day"))
print(went.successes, went.message)
```

Its `event` gives its [log](#the-log)'s next entry, waiting for one.

From the shell, a line written to `command`'s file in [`/sys`](/mcos/dev/#calling-a-method-from-the-shell) runs it. The command is one
argument, in double quotes, with single ones round it all for the shell:

```sh
echo '"time set day"' > /sys/class/operator/operator0/methods/command
```

What the game answered isn't said there: [`evtest operator0`](#with-evtest) shows it.

Its methods are `/dev/operator0`'s [ioctls](/mcos/dev/#a-devices-methods-are-its-ioctls) too; the file has no bytes.

## With evtest

[`evtest`](/programs/evtest/) prints each command the card runs, any program's, and what the game answered, until Ctrl+C:

```
$ evtest operator0
Device: operator0, type operator, id:0a6d92be-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=command command="time set day" key=commands.time.set.absolute message="Set the time to 1000\n" result=1000 successes=1
```

The fields are the ones [`command`](#methods) answers with.

## Methods

### command(text) → {successes, result, message, key}

Runs a server command, with or without its leading `/`, and answers with what the game gave of it,
as an HTTP response is a server's: the card ran it, and the rest is the command's own.

<!-- lua-fragment -->
```lua
local ok, answer = board.invoke(card, "command", "time set day")
-- ok = true, answer = {successes = 1, result = 1000, message = "Set the time to 1000\n", key = "commands.time.set.absolute"}
```

| Field | Value |
|---|---|
| `successes` | how many of its runs succeeded (a command block's success count: 0, it didn't work; more than 1 for a command run for several targets, such as `execute as @e ...`) |
| `result` | its last run's value (what `execute store result` would keep), when it succeeded |
| `message` | what it said, its lines, each ending in a new line: words for a person, never to parse |
| `key` | its last message's translation key (`commands.time.set.absolute`, `argument.item.id.invalid`), the same in every language the server speaks; `""` when it said nothing, or nothing translatable |

A command that didn't work still answers, with `successes = 0`: only an empty command fails the
call, with `bad_argument` (`expected = "command"`), or one that isn't UTF-8 (`expected =
"printable"`). A command is text, as a program writes it, in UTF-8, and so is what the game says.

## The log

Each command it runs, any program's, is an entry in its `events` queue: `{event = "command", command,
successes, result, message, key}` (`command` as it ran, its `/` dropped, the first 2 KiB of a longer one), and `lost` when entries went
before it. Entries nobody has read yet are saved with the world.

## Examples

Endless day: at dusk the program runs two commands:

```lua
{% include operator-daylight.lua %}
```

A file of commands run through the card's `command`, each logged, stopping at the first that fails:

```lua
{% include operator-script.lua %}
```

A greeter at the door: a redstone card hears a pressure plate, `command` runs a `title` command, and its
`message` says who it was shown to:

```lua
{% include operator-greeter.lua %}
```
