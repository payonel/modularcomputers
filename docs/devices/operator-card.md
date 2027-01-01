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

`/dev/operator0` (`operator1` for the next card) runs commands.

- **Write:** a line written is a call of the card's `command` method, by its own name, as an ioctl
  is: `command <text>`, everything after `command` the command's text, one argument
  (`command time set day` is `command("time set day")`; a leading `/` is allowed), run at once. A
  write whose command succeeded in no run fails (`EINVAL`); the card's log then says what the
  server answered. A line that is not `command`'s call (the command alone, `time set day`), or
  `command` with no text, fails the same way.
- **Read:** its log, a line for each command it runs (any program's), from the moment the file was
  opened: the command, how many of its runs succeeded, its result and what it said. A read waits for
  the next one, so a `cat` or `tail -f` left running shows commands as they run. The card keeps as many
  as its `events` [queue](/concepts/queues/) holds; a `lost n` line says some went before a reader took them.
- **Poll:** `IN` and `PRI` once a line is there to read.
- **From a program:** its methods below, with the [devices library](/mcos/devices-library/):
  `devices.open("operator0").command("time set day")`; and `read`, its log's next entry as a table, waiting
  for one.
- **ioctls:** the same methods, by name, in any open mode, and `read`, which
  [never waits](/mcos/dev/#a-devices-methods-are-its-ioctls). A failure is `nil`, its why, `EINVAL` (`EIO` for a `fault`) and the
  failure.
  `setLabel` sets its label, as on every device file.

```sh
tail -f /dev/operator0 &
echo command time set day > /dev/operator0
```

The `tail` shows the command as it runs: `time set day: 1 1000 Set the time to 1000`.

## With evtest

[`evtest`](/programs/evtest/) prints each command the card runs, any program's, and what the game answered, until Ctrl+C:

```
$ evtest operator0
Device: operator0, type operator, id:0a6d92be-...
Queues: events (lossy)
Testing ... (interrupt to exit)
1 events event=command command="time set day" key=commands.time.set.absolute message="Set the time to 1000\n" result=1000 successes=1
```

The fields are the ones [`command`](#methods) answers with. `cat /dev/operator0` prints the same, shorter.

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

Endless day: at dusk the program writes two commands to the card's file:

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
