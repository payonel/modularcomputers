---
title: Terminal
section: Devices
order: 10
---

A terminal is a screen and a keyboard in one device, like a VT100 on a serial line. A program writes
text to it, with escape sequences to move the cursor and set colors, and reads back the keys typed.

<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Type | `terminal` |
| Tiers | 1 (50 by 16, monochrome), 2 (80 by 25, 16 colors), 3 (160 by 50, every color and sixel pictures) |
| Queues | `data` (the bytes typed; lossy) |
| Power | A draw while powered, and a little per write (server settings: see [the draw](/settings/#power-draw) and [the cost](/settings/#power-cost)) |
| Info | `tier`, `width`, `height`, `colors` |

</div>

![A tier 3 screen block showing text and a small magenta sixel picture](/assets/img/screen-tier3.png)
*A tier 3 terminal showing text and a sixel picture.*

For the block you place and look at, see [Screen](/hardware/screen/).

## In mcos

A program uses a terminal through its **tty**, as on Linux: its standard input, output and error,
`/dev/tty` (the terminal of the process that opens it) and `/dev/console`. The kernel's line
discipline sits in between: it echoes what you type, edits the line, turns Ctrl+C into a signal and
`\n` into `\r\n` on the way out. A program draws by writing escape sequences to its tty (see
[What a terminal understands](#what-a-terminal-understands)), and reads keys from it, a line at a
time or, with the line discipline's raw mode (`stty`, `TCSETS`), as they come. The tty's ioctls
(`TCGETS`, `TCSETS`, `TIOCGWINSZ` for its columns and rows) are in [the sys library](/mcos/sys-api/).

Terminals are grouped into the **console**: mcos reads the keys typed at any of them and writes to
all of them through `/dev/console`. The console's size is the largest every terminal in the group
can show. See [/dev](/mcos/dev/).

Each terminal also has a file of its own, `/dev/terminal0` (`terminal1` for the next):

- **Read:** it has no data of its own, so a read says what it is, a line each:

  ```
  type terminal
  id id:3f2a...
  path -
  label -
  methods getSize write
  ```

- **Write:** refused. Opening it to write fails with `EACCES`; a program writes to the terminal
  with its `write` method.
- **Poll:** always ready for `IN` (that text). Ready for `PRI` while keys wait
  that this file hasn't read.
- **ioctls:** the terminal's methods below, by name, with their arguments. A method that answers
  nothing gives `true`; a failure is `nil`, its why, `EINVAL` (`EIO` for a `fault`) and the failure itself (see
  [/dev](/mcos/dev/)), or `ENODEV` once the terminal is gone. `setLabel` sets its label, as on every device file.

```lua
local devices = require("devices")
local screen = assert(devices.open("terminal0"))
local columns, rows, mostColumns, mostRows = screen.getSize()
screen.write("\27[2J")  -- clears it
```

A write with the terminal's method skips the tty: it reaches that one terminal, raw (no `\r` added),
and works from a program with no terminal of its own (a service). Every terminal is in the console's
group, so what the console writes shows there too. Its file has the `read` ioctl on its `data`
[queue](/concepts/queues/), but read keys through the tty: the kernel reads the console for it.

## With evtest

Watch the keys at `/dev/tty`, the terminal you're at. [`evtest`](/programs/evtest/) prints each one as it goes down,
repeats and comes up, until Ctrl+C. Here Shift+`a`, then the up arrow (the first line is the Enter that started it):

```
$ evtest /dev/tty
Device: /dev/tty, a terminal line
Testing ... (interrupt to exit)
release key=13 (enter) bytes="\27[13;1:3u"
press   key=57441 (left shift) mods=shift bytes="\27[57441;2u"
press   key=97 (a) mods=shift text="A" bytes="\27[97;2;65u"
release key=97 (a) mods=shift bytes="\27[97;2:3u"
release key=57441 (left shift) bytes="\27[57441;1:3u"
press   key=(up) bytes="\27[A"
release key=(up) bytes="\27[1;1:3A"
```

It asks the terminal for that while it runs, with the [kitty keyboard protocol](#what-a-terminal-understands). With `-a`
it asks for nothing, and prints what most programs get, a press's bytes:

```
$ evtest -a /dev/tty
Device: /dev/tty, a terminal line
Testing ... (interrupt to exit)
data "A"
data "\27[A"
```

[/dev](/mcos/dev/#the-keyboard) explains the fields, has the same in Lua, and says what to expect coming from
OpenComputers.

A terminal's own file can't be watched: a key goes to whoever reads it first, and the console reads them all, so `evtest`
sends you to the tty:

```
$ evtest /dev/terminal0
evtest: /dev/terminal0: the console reads its keys; watch them with evtest /dev/tty
```

## Methods

### write(text) → nothing

Sends `text` to the terminal. Escape sequences in it are decoded by the terminal itself. Writes are
raw: a line feed only moves the cursor down, unless the program turns on new line mode (`ESC[20h`),
so write `\r\n` for a new line. Each write costs a little power.

### getSize() → columns, rows, maxColumns, maxRows

The size now, then the largest it can be made (in the console's group, the group's largest). A
program resizes it with xterm's sequence `ESC[8;rows;cols t`, up to the largest; `ESC[18t` reports
the size and `ESC[19t` the largest. [`resize`](/programs/resize/) does it from the shell.

## What's typed

What's typed waits in the terminal's one [queue](/concepts/queues/), `data`, as a serial line gives it:
bytes, the keys typed at this terminal (an arrow key is its escape sequence's bytes among the others) and
the terminal's answers to reports (such as the cursor position). `board.read(terminal, "data")` takes all
that's there, or at most as many as asked. With nothing typed it gives nil.

It holds at most 1024 bytes; a key with no room is dropped, whole, and the terminal's bell rings to say so,
as a PC beeps. Keys typed while no program runs on the computer are dropped too, in silence.

Typing comes from the screen view: only the terminal a player has open gets the keys.

## What a terminal understands

All tiers use the same VT decoder, and differ in colors:

| Tier | Model | Colors | Answers Device Attributes (`ESC[c`) with |
|---|---|---|---|
| 1 | VT102 | one phosphor, shown as intensities (bold, normal, reverse) | `ESC[?6c` |
| 2 | VT525 | the 16 basic colors (others show as the nearest) | `ESC[?65;22c` |
| 3 | VT340 | every 24-bit color, and sixel pictures (`DCS q`) | `ESC[?63;4;22c` |

It understands the common xterm subset: cursor movement, erasing and editing, scroll regions, SGR
(bold, reverse, 16, 256 and 24-bit colors), the alternate screen, the cursor's shape, autowrap (`?7`),
application cursor keys (`?1`), bracketed paste (`?2004`), sixel display mode (`?80`), device status
and cursor position reports, the kitty keyboard protocol (`ESC[>…u` pushes its flags, `ESC[<u`
pops them: 1, a key's bytes never mean another's; 2, its repeats and releases; 8, every key, Shift and Ctrl alone too;
16, the text a press typed), and a VT420's rectangle copy and fill (DECCRA `ESC[t;l;b;r;1;t;l;1$v`,
DECFRA `ESC[c;t;l;b;r$x`). Anything else is parsed and ignored. A BEL (`\a`) rings the terminal's bell at its block.

Every tier reads text as UTF-8, as terminal emulators do today: a program writes UTF-8 bytes, and
the terminal shows the characters (a byte that isn't UTF-8 shows as `�`). Each character takes the
cells its width says, as glibc's `wcwidth` gives it (each code point its own width, as xterm's):

- most characters, accented letters, box drawing: one cell;
- CJK and most emoji: two cells;
- combining marks (an accent written after its letter) and format characters (a zero-width joiner):
  none, they go on the character before.

The table is mcos's `/usr/share/wcwidth`, so a program that measures text (mcos's line editing) and
the screen agree. Keys typed and pasted reach programs as UTF-8. The DEC character sets work too:
`ESC ( 0` puts DEC's line drawing in G0 (`ESC ( B` back to ASCII, `ESC ( A` the UK set), `ESC ) 0`
in G1, and SO (`\14`) and SI (`\15`) shift between them; `lqqk` in line drawing is `┌──┐`.

![A tier 3 screen's view: box drawing, Chinese and Japanese, an emoji, café spelled two ways, DEC line drawing](/assets/img/terminal-utf8.png)
*UTF-8 on a tier 3 screen: wide characters in two cells, an accent combined, DEC's line drawing.*

Box drawing (U+2500 to U+257F), block elements (U+2580 to U+259F) and braille (U+2800 to U+28FF)
aren't drawn from the font: the terminal draws them itself, filling their cells, as terminal
emulators do, so lines join from cell to cell (light, heavy, double, dashed, rounded and diagonal),
blocks and shades meet, and braille's dots sit on their grid, for drawings and charts made of text.

![Blocks, shades, quadrants and braille; double lines, dashed lines, diagonals and a rounded box](/assets/img/terminal-shapes.png)
*Characters the terminal draws itself.*

Some sequences a program uses most (`ESC` is `"\27"` in Lua):

| Sequence | Does |
|---|---|
| `ESC[row;colH` | moves the cursor (from 1;1, the top left) |
| `ESC[2J` | clears the screen |
| `ESC[K` | clears to the end of the line |
| `ESC7`, `ESC8` | saves the cursor, puts it back |
| `ESC[0m` | plain text again |
| `ESC[1m`, `ESC[7m` | bold, reverse video |
| `ESC[31m` to `ESC[37m`, `ESC[41m` to `ESC[47m` | a text color, a background color |
| `ESC[38;2;r;g;bm` | a 24-bit text color (`48` for the background) |
| `ESC[?25l`, `ESC[?25h` | hides the cursor, shows it |
| `ESC[?1049h`, `ESC[?1049l` | the alternate screen (a full-screen program's), and back |
| `ESC[6n` | asks where the cursor is: the answer, `ESC[row;colR`, comes back as typed |

`/usr/bin/vtdemo.lua` shows every tier's colors and a picture.

### The mouse

In a screen's view the mouse works as on xterm: nothing reaches a program until it asks, with the
same modes, and then each click, release, wheel notch or move (as it asked) comes as typed input,
at the cell it was over (columns and rows from 1).

| Sequence | Reports |
|---|---|
| `ESC[?9h` | presses and the wheel only (X10's), no modifiers |
| `ESC[?1000h` | presses, releases and the wheel |
| `ESC[?1002h` | those, and moves while a button is held (drags) |
| `ESC[?1003h` | those, and every move |
| `ESC[?1006h` | reports in SGR's encoding: `ESC[<b;x;yM`, `m` for a release |
| `ESC[?…l` | turns one off; `ESC c` (a reset) turns them all off |

Without `1006`, a report is X10's: `ESC[M` and three bytes, the button, the column and the row,
each 32 past its number (so a position past 223 can't be reported). The button: 0 left, 1 middle,
2 right (3: a release, in X10's encoding), 64 and 65 the wheel up and down, plus 32 for a move;
Shift adds 4, Alt 8, Control 16. While no program tracks the mouse, the wheel scrolls the screen
view back over what scrolled off.

```lua
{% include terminal-mouse.lua %}
```

Lines that scroll off the top of the main screen are kept, 200 of them, and the screen view scrolls
back over them. They are lost when the terminal loses power (its computer turned off or restarted)
or its block unloads, and `ESC[3J` clears them.

## Examples

A clock in the corner of your terminal, drawn with escape sequences written to the tty while you
work (start it with `&`):

```lua
{% include terminal-clock.lua %}
```

The terminals on the bus and their sizes, from each one's `getSize`:

```lua
{% include terminal-list.lua %}
```

A notice in the middle of a screen, written with the terminal's own `write`:

```lua
{% include terminal-sign.lua %}
```
