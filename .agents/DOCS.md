# Writing the manual (`docs/`)

The manual is a Jekyll site built by GitHub Pages from `docs/` on `master`, patterned after
OpenComputers' wiki (ocdoc.cil.li): a front page that sells the mod, one page per block, item and
device with a fixed layout, a reference for every program and API, and numbered tutorials.

## Rules

- **Facts come from the code**, which is the truth: read the block, item, device, recipe JSON and
  language files. Never invent a number, recipe, tier or behavior; if the code doesn't say, leave it out.
  A page written from memory of OpenComputers is wrong: this is a different mod.
- **No device timing** (the user's, 2026-10-29): a page says what a device does, never how long it
  takes, how fast it goes or how often it looks (no "a tick", "10 blocks a second", "a player's
  walking pace"): timing is the mod's to change, with settings or other mods, and a program waits
  for an end, never for a time. Power drawn "a tick" is a unit of power, not timing.
- **Words:** "bus" and "device", never "component". The Java side is "the host".
- **Names:** "Modular Computers" in full on every page. Never name the machines the mod was built
  on, and never use a person's name other than `payonel`.
- Tone: plain and friendly, short sentences, "you". Say what a thing is for before how it works.
- A change to a block, item, device or program updates its page in the same commit.

## A page

Front matter, then Markdown (kramdown, GitHub-flavored; tables and fenced code work):

```yaml
---
title: Tier 1 Case          # the page's heading and its sidebar entry
nav: Case                   # optional shorter sidebar text
section: Hardware           # one of _config.yml's wiki_sections
order: 10                   # place within the section (lower first)
---
```

- Each section has an `index.md` (`order: 0`) listing its pages with a line each.
- **Links** are root-relative with a trailing slash: `[Case](/hardware/case/)`. The layout adds the
  site's base path. External links are absolute. Link every first mention of another page's subject.
- **Images** go in `docs/assets/img/`, referenced `![alt text](/assets/img/name.png)`; always alt text.
  No placeholder images: no image is better than a missing one.
- **Callouts:** a paragraph followed by `{: .note}`, `{: .tip}` or `{: .warn}`.
- **Infobox** (blocks, items, devices), at the page's top, before the first paragraph:

```html
<div class="infobox" markdown="1">

### Facts
| | |
|---|---|
| Kind | Block |
| Stack | 64 |

</div>
```

## Page shapes

- **Block or item:** one-sentence summary; infobox (kind, stack size, tiers, recipe in words,
  power if any); *Use* (what it is for and how to place or use it); *Crafting* (the recipe, in words,
  with its quirks, e.g. a disk in a recipe loses its files); *Notes*.
- **Device (card, sensor, disk...):** summary; infobox (slot, tier, power); *In mcos* (first the
  `devices` library, a short program that gives a command and takes what comes; then the shell, its files in `/sys` and a method
  called there; then that its `/dev` file's ioctls are its methods, and its bytes if it has any); *With evtest* (the user's, 2026-12-31: what `evtest` prints for it, a
  real sample, or that it has no queues; `docs_check.py` requires it); *Methods* (every method the device has, none
  missing, checked against its `@Method`s: each as a `### name(args) → results` heading, a
  sentence, then the notes and failures); *Events* (each event's fields, and its interrupt); *Faces*
  if it takes them; *Examples* (several complete programs, the user's ask: real uses, each included from `docs/examples/` and run by a test).
- **Program:** from its man page and its header comment: synopsis, options, exit statuses, an
  example, and where it differs from GNU. The man page is the source; keep the two in agreement.
- **Tutorial:** a prerequisites list, then **the whole thing first** (the user's: show the code,
  and a reader pulls what they need from it): every file complete (programs, definitions,
  settings) and every command in order, as tested examples (`docs/examples/`, included); then
  numbered steps each saying what to do and what you will see, what goes wrong and how to fix it,
  and a link to the next tutorial. Where a mechanism has defaults (a service's actions), show them
  written out in full too, named, so a reader can copy and change one.
- **Concept:** what it is, why the mod works that way, what a player or program sees.

## Lua in pages

- A page shows a complete program by including it: a fenced `lua` block holding
  `{% include name.lua %}`, from `docs/examples/` (Jekyll's includes directory; the files are also
  published there, for download). Show a whole program, not a fragment: the manual teaches that a
  program blocks (a read, `sys.sleep`, `sys.poll`) and never yields.
- **An example uses the calls that wait** (the user's, 2026-12-31): the `devices` library, `http`, `io` and
  `sys`, and stays simple. Most players need only `devices` and `io`, so a device's page shows those.
  The board never waits, and the pages about it and about files that don't wait
  (`mcos/dev`, `mcos/sys-guide`, `mcos/sys-api`, `os/syscalls`, `concepts/queues`, `concepts/device-layers`) show the loop to
  write round `sys.poll` or `board.waitForInterrupt`. Only an example about lower-level programming
  (`sys-*`, `layers-board`, `os-*`), or one that waits for several things at once, has such a loop.
- Every example in `docs/examples/` is run by a test, and `DocsLuaTest` compiles every `lua` block
  in every page. The tests are in `common/src/test/.../runtime/` (`ExamplesTest` and one class a
  group of devices, `*ExamplesTest`, each on `McosHarness`: a computer booting mcos); a device only
  a world makes runs its examples in a server game test (`*ExamplesGameTest`). A block that is only a fragment (a signature, an ellipsis) has a
  `<!-- lua-fragment -->` line before it. Add a test when you add an example.
- **Java in pages** (the host's inbox, for other hosts) is included the same way from
  `docs/examples/*.java`, uses LungoLua alone, and is compiled and run by `DocsJavaTest`. Code for
  other languages' ports (C#) isn't the manual's: LungoLua keeps and tests it, and a page links to it.
- **A setting is documented on `settings.md` only** (the user's, 2026-11-18): its key, default, what
  it does and its values, grouped as the file is. Another page says only that a behavior is a server
  setting and links to its group's anchor (`[Settings](/settings/#robot)`), giving no value, as it
  gives no timing. The page is written by hand, and `ModConfigTest` fails when it disagrees with the
  settings.
- Code highlighting comes from rouge, colored by `assets/style.css`.

## Checking

`scripts/docs_check.py` checks every page's front matter and every internal link and image. With
Ruby installed, `cd docs && bundle exec jekyll build` builds the real site.

## Screenshots

They come from the client game tests (`./gradlew :fabric:runProductionClientGameTest`, then
`fabric/build/run/productionClientGameTest/screenshots/`): copy one to `docs/assets/img/` under a
plain name, and look at it before using it. The tests' pictures change when the art does; take them
again then.
