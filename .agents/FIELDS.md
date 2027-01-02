# The field dictionary

The words devices answer with, and the rules for them (the user's, 2026-11-10: one set of words
and rules, every API checked against it). A device's answers and events use only words defined
here, each with its one meaning; a new word is added here, with its meaning, in the commit that
first uses it. Failures are the one shape the code enforces (`runtime/Failure`); everything else is
kept by this document and the test that checks the code against it.

## The rules

1. **A word means one thing everywhere.** A field named here means what this says, on every
   device, in an answer, an event or a failure.
2. **A fixed field's value is a word from a closed set** (`event`, `why`, `reason`, `expected`,
   `kind`, `condition`...), written in the code as a literal or a named constant, never built from
   text (concatenated, formatted, taken from the world). A word carried in a variable came from
   one of those (an action's result carries its method's name, recorded as the action started).
3. **No data inside a string.** A number is a number field, a list a list; a string a program would
   have to cut up is two fields. A `message` is a person's words, never parsed.
4. **Every field of a shape is always there** (the user's, 2026-11-18). A table's shape may depend
   on the one field that says what it is (`event`, `why`, `kind`, `state`): each value has its own
   shape, every field of it always there (a field card's `get` idle is `{state}`, holding
   `{state, name, id, at}`). Within a shape:
   - **a string is never nil**: `""` when there's nothing to say (a disk with no label);
   - **a number's "none" is its own documented value** (`status = 0`, `distance = -1`);
   - **a flag may be left out for false** (nil is false in Lua, and false is never special: a
     frame's `broadcast` is there only when true);
   - **a field whose value is a thing (a table) is left out while that thing doesn't exist**: a
     Disk Station's slot with no disk has no `source`, a result with nothing to give has no
     `result`.
5. **`event` is what caused it.** An event a method caused carries that method's name, literally,
   always; a device's own news (no method caused it) has its own word, listed below, never a
   method's name (the user's, 2026-11-06). So an `event` naming a method means that method caused it.
6. **A refusal is `false, {why, ...}`**, its shape its why's (below), built only by `Failure`. A call
   that did what it was asked answers `true` and its values, even when what it reports went badly
   (a 404, a command that didn't work, a use that did nothing): that's the response, not a refusal.
7. **A result's failure is flat:** a result that ended badly has its why's fields beside `why`, and
   its `call`.
8. **A device's state is a `get`; what happens on it waits in its queues** (`.agents/QUEUES.md`: the
   user's, 2026-12-30), each lossless or lossy, a `/dev` file reading them from its open on, never a
   backlog. **Every item of a device's queues has a `seq`**, its number on that device; an action's
   result has `action` too, the number its call answered.
9. **A thing is `{kind, name, id, at}`:** what sort of thing, its registry id, its own UUID (`""`
   for a block), where. A thing's further fields depend on its `kind` (a block's `container`, a
   fluid's `amount`), each always there for its kind.
10. **A field name is camelCase** (`maxDamage`), as the methods are (`walkTo`); a value from a
    closed set is snake_case (`missing_inputs`, `internal_error`). (The user's, 2026-11-10.)
11. **`id` is the id of the thing the table describes; another thing named by its id has a field
    named for what it is** (`docked`, `disk`, `address`), so the name says what the id names.
    `busy` and `held` name the device to wait on as `id`: the why is about that device.
12. **`size` is a thing's size; `bytes` an amount read, written or moved.**
13. **Every swing has its result**, whatever it met, the thing it met its result (the user's,
    2026-11-10: a swing at the air is a swing, `true`, its end saying so).

## Whys

A refusal's (`Failure`'s builders) and a result's or notice's (`DeviceQueues`'). Every field always there.

| why | fields | means |
|---|---|---|
| `busy` | `id`, `queue` | wait: another action runs; the queue named, of the device named, has something when it's over |
| `held` | `id`, `queue` | wait: a field holds the robot (the robot's device id), its `events` saying when it's let go |
| `drifted` | `drift` | a positional command off its robot's spot |
| `fault` | `condition`, `part`, `message` | the machine itself: `missing` a part, `io_error`, `internal_error` |
| `bad_argument` | `argument`, `value`, `expected` | an argument it can't use |
| `bad_state` | `of`, `value`, `expected` | the call is fine; what it acts on isn't in the state it needs |
| `denied` | `reason`, `value` | not allowed |
| `limit` | `of`, `max` | over a limit (`of` a lossless queue's name: it's full, its results or frames unread; `arguments`: a call given more than the computer's RAM holds, `max` in bytes) |
| `network` | `reason`, `message` | failed in transit, the other end answered badly, or the port is another's |
| `not_found` | `kind`, `value` | what it names isn't there |
| `symbolic_link` | `at`, `target` | a disk path met a link: the OS goes on from it |
| `missing_inputs` | `name`, `call` | a craft's grid makes nothing (a result) |
| `no_space` | `name`, `call` | no room for what a craft makes (a result) |
| `blocked` | `name`, `face`, `call` | a move met something (a result; a field's notice, without `call`; robotics' notice, `position` for `call`: a pathfinding walk's way met what it didn't expect); `name` the block's id, or (a robot's) the type's id of a thing that stopped it (walking, one it couldn't push out of its way; on its thrusters, any) |
| `stopped` | `call` | a program's `stop()` ended it (a result) |
| `lost` | `name`, `id`, `at`, `call` | what it acted on is gone |
| `unbreakable` | `name`, `id`, `at`, `call` | the game won't let it break (a swing's result) |
| `interrupted` | `call` | an action under way at a save that couldn't go on |
| `shove`, `fall`, `held` | (robotics' notices: `drift`; `drift`, `below`; `id`) | what no program asked for |

## Events: each device's words

An event's `event` is the method that caused it, or one of the device's own-news words here.

| Device | Class | Own news (no method caused it) |
|---|---|---|
| robotics | `RoboticsDevice` | `notice` (its `why`: shove, fall, held, blocked) |
| energy field card | `FieldCard` | `notice` (its `why`: lost, blocked, fault) |
| redstone card | `RedstoneCard` | `change` (a face's state) |
| weather sensor | `WeatherCard` | `change` |
| GPS card | `GpsCard` | `change` (its place or heading) |
| motion sensor | `MotionSensorCard` | `motion` |
| audio sensor | `AudioSensorCard` | `sound` |
| network card | `NetworkCard` | `arrived` (a frame came) |
| charging pad | `ChargingPad` | `docked`, `undocked` |
| sound card | `SoundCard` | `buffer` (how full its buffer is) |
| an internet connection | `InternetConnection` | `buffer` (how full what it has to send is) |
| an internet listener | `InternetListener` | `connection` (another computer connected) |
| an internet UDP port | `InternetUdp` | `datagram` (one came) |
| the bus | `Bus` | `joined`, `left` |
| the computer's power | `BoardPower` | `battery` (a battery's charge reached a mark) |
| disk | `Disk` | `create`, `modify`, `format` |

Every other event is a method's: an action's result (`walk`, `craft`, `move`, `set`...), a disk's
`remove`, `rename` and `write` changes, the network card's `send` and `broadcast`, the internet
card's `request` and `connect`, a request's, a connection's and a disk's open file's `close`, the operator card's `command`. The notices are built inside `DeviceQueues`
(`notice`); the sensors' events in `CardWorld`, with their card's words. `FieldDictionaryTest`
reads this table and the Fields below and checks the code against them.

## Fields

| Field | Means | Type | Where |
|---|---|---|---|
| `action` | the number the action's call answered: this is its result; in the internet card's log, the number its request's or connection's call answered | number | results, internet card |
| `address` | the other end's, on its network: another card's (its id), or an internet one (`93.184.216.34`) | string | network card's frames and log, datagrams |
| `amount` | how much fluid, in the game's units | number | a scan's fluid |
| `args` | an action's arguments, as the program gave them | list | `call` |
| `argument` | which argument, from 1 | number | `bad_argument` |
| `at` | where, `{forward, right, up}` in the computer's frame (blocks); a link's path on a disk (`symbolic_link`) | table / string | things, sightings, `lost`, the field card's `get`, `symbolic_link` |
| `bay` | which battery bay, from 0 | number | the power's `battery` |
| `below` | what a fall has under it | string | robotics' `fall` notice |
| `block` | an IMA ADPCM block's size, bytes (WAV's block align) | number | sound card's format |
| `broadcast` | whether a frame was a broadcast | boolean | received frames, `arrived` |
| `buffer` | the power it holds now | number | charging pad's `get` |
| `bytes` | a size in bytes moved (a frame's, a body's) | number | network and internet logs |
| `call` | `{args, progress}`: what an action was given, how far it got | table | a result that isn't ok |
| `capacity` | the most it holds (a disk's bytes; a pad's or a battery's power; a sound card's or a connection's buffer, bytes; a queue's items or bytes) | number | disk, charging pad, the power's `battery`, sound card, internet connection, `board.queues` |
| `cause` | why the board last shut down (a word) | string | `lastShutdown()` |
| `channels` | a sound format's channels | number | sound card |
| `charging` | whether the pad is charging a robot | boolean | charging pad |
| `command` | a server command as it ran | string | operator card's log |
| `condition` | what's wrong with the machine (`missing`, `io_error`, `internal_error`) | word | `fault` |
| `container` | a block's container size, in slots | number | a scan's block |
| `count` | how many items | number | items |
| `current` | the boot entry booted now (`-1` none) | number | EEPROM's `getBoot` |
| `damage` | an item's wear | number | items |
| `data` | a frame's or a datagram's bytes | string | received frames, datagrams |
| `disk` | a disk's id (a boot entry's) | string | EEPROM's boot entries |
| `doc` | what a queue is for, a sentence | string | `board.queues` |
| `docked` | the board id of what's on a charging pad (`""` nothing) | string | charging pad's `get` |
| `dropped` | how many of what a broken block dropped stayed in the world | number | a swing's `result` |
| `distance` | how far between two cards, meters; `-1` none reached | number | network card |
| `drift` | how far a robot is off its spot, `{x, y, z, heading}` (all 0 on it; `heading` the degrees it's turned to the right, negative to the left) | table | `drifted`, notices, robotics' `get` |
| `encoding` | a sound format's encoding | word | sound card |
| `entries` | the boot entries | list | EEPROM's `getBoot` |
| `event` | what an event is (rule 5) | word | every event |
| `expected` | the word for what it needs (a type, a state) | word | `bad_argument`, `bad_state` |
| `face` | a side, as `Face` names it: what holds the device's (front, back, left, right, up, down) | word | redstone, `blocked`, robotics, pistons |
| `fluid` | a waterlogged block's fluid (registry id) | string | a scan's block |
| `forward`, `right`, `up` | the three parts of an `at`: distances from the computer itself, in its own frame (blocks) | number | inside those tables |
| `from` | where a frame came from (an address); a rename's old path | string | received frames, disk's `rename` |
| `hardness` | a block's hardness, the game's | number | a scan's block |
| `headers` | an HTTP response's headers, by name in lower case | table | an internet request's result |
| `heading` | which way it faces, in degrees, as the game's (0 south, 90 west, 180 north, -90 east); in a `drift`, how far it's turned to the right of the way its last command left it (over -180 to 180) | number | robotics' positions (as the robot believes), a `drift`, the GPS card's `get` and `change` |
| `host` | the host connected to, as given | string | internet log |
| `id` | a thing's or device's own UUID (`""` for a block) | string | things, `busy`, `held`, devices, the bus's `joined` and `left` |
| `kept` | how many of what a broken block dropped a swing caught | number | a swing's `result` |
| `key` | a Minecraft message's translation key | string | operator card |
| `kind` | what sort of thing (`entity`, `item`, `block`, `fluid`, `air`; `not_found`'s `device`, `file`...) | word | things, `not_found` |
| `label` | a device's label (its item's, block's or robot's name) or a boot entry's | string | device info, boot entries, items |
| `length` | how many bytes, from an `offset` | number | a raw disk's `write` change |
| `legs` | whether the robot stands on its legs | boolean | robotics' `get` |
| `level` | a redstone face's signal, 0 to 15 | number | redstone |
| `lossless` | whether nothing in a queue is ever thrown away (full, it refuses) | boolean | `board.queues` |
| `lost` | how many items went between this one and the one read before it, a lossy queue full (left out: none) | number | a lossy queue's items |
| `max` | a limit's most | number | `limit` |
| `maxCount` | the most a stack of an item holds | number | items |
| `maxDamage` | an item's most wear (0: it doesn't wear) | number | items |
| `message` | a person's words, never parsed | string | `fault`, `network`, a request's result, operator, `lastShutdown()` |
| `method` | an HTTP method | word | internet card |
| `millis` | how long it took, milliseconds | number | internet log |
| `missing` | what was waited on isn't there | boolean | `board.waitForInterrupt`'s answer (as a word, `fault`'s `condition`) |
| `mode` | a disk's format (`hfs`, `raw`) | word | disk |
| `modified` | when a file last changed, the world's milliseconds | number | disk's `stat` |
| `name` | what a thing is called: a registry id for the game's things (a block's, an item's, an entity type's) | string | things, items, sightings, whys (`blocked`'s: a block, or a thing in a robot's way) |
| `next` | the boot entry to boot once next (`-1` none; entries count from 0) | number | EEPROM's `getBoot` |
| `new`, `old` | the weather now and before | word | weather's `change` |
| `number` | a boot entry's number | number | EEPROM's boot entries |
| `offset` | a byte offset on a raw disk | number | a raw disk's `write` change |
| `of` | of what (a limit's, a bad state's) | word | `limit`, `bad_state` |
| `ok` | how a result or a record went | boolean | results, logs |
| `options` | what a boot entry's file is given (a kernel's command line) | string | EEPROM's boot entries |
| `order` | the boot order | list | EEPROM's `getBoot` |
| `part` | which part a fault is with | word | `fault` |
| `path` | a path on a disk | string | disk |
| `percent` | the mark a battery's charge reached, 0 to 100 | number | the power's `battery` |
| `pathfinding` | whether the robot finds its way round things | boolean | robotics |
| `planned` | where its last command left it, as a position | table | robotics' `get` |
| `port` | the port connected to, listened on or opened; a datagram's, its sender's | number | internet log, `openUdp`'s result, datagrams |
| `position` | where it is: `{x, y, z, heading}` from its origin | table | robotics (`get`; its `blocked` notice: where it stood as it met it) |
| `prefetched` | how much of a queue is in the computer's memory already, off the device | number | `board.queues` |
| `powered` | what a redstone card puts out on a face | number | redstone |
| `progress` | how far an action got, in its arguments' terms | any | `call` |
| `queue` | the name of a device's queue | word | `busy`, `held` |
| `rate` | a sound format's samples a second | number | sound card |
| `reason` | why, a word from its why's closed list | word | `denied`, `network` |
| `result` | a done action's answer; a Minecraft command's value | any | results, operator |
| `sent` | a request body's whole size, bytes; how much a closed connection sent in all | number | internet log's `progress`, a connection's `close` |
| `seq` | the item's number on its device: each more than the one before, gaps normal | number | every item of a queue but bytes |
| `size` | a file's size in bytes (a directory's 0; a link's its target's length) | number | disk's `stat` |
| `slot` | a container's slot, from 1 | number | items in containers |
| `solid` | whether a block can't be walked through | boolean | a scan's block |
| `source` | whether a fluid is a source block | boolean | a scan's fluid |
| `state` | what a device is doing (a word: robotics' `walking`, the field card's `holding`); a scanned block's block state, its properties' values (vanilla's word) | word / table | robotics, field card; a scan's block |
| `status` | an HTTP status; `0` no response | number | internet card |
| `stored` | the power it holds now | number | the power's `battery` |
| `successes` | how many of a Minecraft command's runs succeeded | number | operator card |
| `target` | a symbolic link's target | string | `symbolic_link`; a link's disk `stat` (`type = "link"`) |
| `tier` | a device's tier | number | disk info |
| `time` | when, the world's time | number | `lastShutdown()` |
| `tls` | whether a connection is TLS's | boolean | internet log |
| `took` | how many cards took a frame | number | network log |
| `type` | what kind of device (`storage`), or of path (`file`, `directory`, `link`) | word | device info; disk's `list` and `stat` (its shape by its type) |
| `url` | a URL | string | internet card |
| `used` | how much is in use (a disk's bytes; a sound card's bytes left to play; a connection's left to send; what's still in a device's queue) | number | disk, sound card, internet connection, `board.queues` |
| `value` | what was given or named, as given | any | `bad_argument`, `bad_state`, `denied`, `not_found` |
| `waiting` | how many connections wait to be accepted | number | internet listener's events |
| `why` | a failure's word | word | failures, results, notices |
| `wireless` | whether a network card is a WLAN card | boolean | network card info |
| `x`, `y`, `z` | the three parts of a place, or of how far from one (a `drift`), in blocks, as the game's: x east, y up, z south | number | robotics' positions (as the robot believes), a `drift`, the GPS card's `get` and `change` |

Not answers, so not here: the keys a device uses to save itself (`saved`), and the save format's own
(`k`, `v`).

## Notes on particular words

- `state` and `type` have two meanings each: an intuitive word twice beats a new one.
- A charging pad's `docked` is whatever is on it, by its board id (rule 11).
- A disk's events are inotify's words (`create`, `modify`, `remove`, `rename`, `format`, `write`);
  `remove`, `rename` and `write` come only from their methods (a raw clone is a `format`).
- "None" in a field that's always there: a charging pad's `docked` and an item's `label` are `""`,
  robotics' `drift` all 0, the EEPROM's `next` and `current` `-1` (entries count from 0), an item's `damage`
  and `maxDamage` 0, a scanned block's `container` 0 and `fluid` `""`.
