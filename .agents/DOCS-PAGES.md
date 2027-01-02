# The manual's page list (fixed, so links resolve)

Section / path (under `docs/`) — owner

Start: `index.md` (front page), `install.md`, `settings.md` (every server setting: the one page that gives their values)
Concepts: `concepts/index.md`, `bus.md`, `faces.md`, `power.md`, `interrupts.md`, `queues.md`, `device-layers.md`, `names.md`, `persistence.md`
Hardware: `hardware/index.md`, `case.md` (tiers 1-3), `broken-case.md`, `screen.md`,
  `cpu.md`, `memory.md`, `eeprom.md`, `boot-manager.md` (what the EEPROM's own program does, for any OS), `disk.md`, `battery.md`, `cable.md`, `expansion-hub.md`,
  `disk-station.md`, `photomask.md`, `robotic-piston.md`, `bot-golem.md`, `charging-pad.md`
Devices: `devices/index.md`, `terminal.md`, `disk.md`, `disk-station.md`, `eeprom.md`, `redstone-card.md`,
  `network-card.md`, `wlan-card.md`, `bluetooth-card.md`, `sound-card.md`, `internet-card.md`,
  `operator-card.md`, `motion-sensor.md`, `audio-sensor.md`, `weather-sensor.md`, `gps-card.md`, `robotic-piston.md`,
  `robotics.md`, `charger.md`, `crafting-card.md`, `piston-card.md`, `energy-field-card.md`
mcos: `mcos/index.md`, `boot.md`, `filesystem.md`, `shell.md`, `dev.md`, `networking.md`,
  `services.md`, `programs.md` (writing programs), `sys-guide.md` (programming with `sys`), `sys-api.md`, `devices-library.md`, `threads.md`, `remote-shell.md`
Programs: `programs/index.md` and `programs/<name>.md` per man page (generated)
Tutorials: `tutorials/index.md`, `first-computer.md`, `first-program.md`, `redstone.md`,
  `two-computers.md`, `disk-station.md`, `service.md`, `device-layers.md`, `from-opencomputers.md`
Your own OS (`os/`): `index.md`, `boot.md`, `keyboard.md`, `shell.md`, `devices.md`, `syscalls.md` (a kernel's system calls, and mcos's), `inbox.md` (the host's inbox: Java on LungoLua alone; a link to the same in C#)

Links are root-relative with a trailing slash: `/hardware/case/`, `/programs/ls/`.
