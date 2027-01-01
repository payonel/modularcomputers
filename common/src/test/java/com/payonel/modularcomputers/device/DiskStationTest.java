package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.machine.Reads;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Result;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A Disk Station's actions, as methods and as set's lines, on a stand-in for its block. */
class DiskStationTest {
	@TempDir
	Path world;

	/** Its block, stood in for: two slots, and a power supply that can run out. */
	private final class Bay implements DiskStation.Bay {
		final Map<String, Disk> disks = new HashMap<>();
		boolean powered = true;
		/** What it's paid. */
		int paid;
		/** Its image's copy fails part way, as a host's disk can. */
		boolean copyFails;

		@Override
		public Disk disk(String which) {
			return disks.get(which);
		}

		@Override
		public boolean pay(int cost) {
			paid += powered ? cost : 0;
			return powered;
		}

		@Override
		public List<Path> copyImage(String image, Path folder, boolean replace) {
			try {
				Path file = folder.resolve("init.lua");
				if (Files.exists(file) && !replace) {
					throw new IllegalStateException("there already");
				}
				Files.writeString(file, image + (replace ? " updated" : ""));
				if (copyFails) {
					throw new java.io.IOException("no space left on the host");
				}
				return List.of(file);
			} catch (java.io.IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		}
	}

	private final Bay bay = new Bay();
	private final DiskStation station = new DiskStation(bay);

	/** A program's running on its computer: its results are kept for it. */
	@org.junit.jupiter.api.BeforeEach
	void aProgramRuns() {
		station.accepting(true);
	}

	/** An action's call answers its number, and how it went is in its actions: done, or the host's fault; one pressed in its GUI the same, and refused while nobody reads the results. */
	@Test
	void howAnActionWentIsItsResult() {
		Disk disk = disk("r");
		bay.disks.put(DiskStation.TARGET, disk);
		Object number = station.install(args()).first();
		assertThat(Reads.raw(station, "actions")).isEqualTo(Map.of("seq", (Long) number + 1, "event", "install", "action", number, "ok", true));
		bay.copyFails = true;
		Object failing = station.update(args()).first();
		station.restore(new java.util.LinkedHashMap<>(station.saved())); // (a save meanwhile: it waits still)
		assertThat(Reads.raw(station, "actions")).isEqualTo(Map.of("seq", (Long) failing + 1, "event", "update", "action", failing, "ok", false, "why", "fault",
			"condition", "io_error", "part", "storage", "message", "i/o error", "call", Map.of("args", List.of(), "progress", 0L)));
		assertThat(station.act("update").error()).as("its GUI's: how it went, said there").isEqualTo("fault");
		assertThat(Reads.raw(station, "actions")).as("and its result, as a program's").isEqualTo(Map.of("seq", (Long) failing + 3, "event", "update", "action", (Long) failing + 2, "ok", false, "why", "fault",
			"condition", "io_error", "part", "storage", "message", "i/o error", "call", Map.of("args", List.of(), "progress", 0L)));
		bay.copyFails = false;
		assertThat(station.act("format").failed()).isFalse();
		assertThat(Reads.raw(station, "actions")).isEqualTo(Map.of("seq", (Long) failing + 5, "event", "format", "action", (Long) failing + 4, "ok", true));
		int paid = bay.paid;
		var results = station.queues().getFirst();
		while (!results.full()) {
			station.act("format");
		}
		assertThat(bay.paid).isGreaterThan(paid);
		paid = bay.paid;
		assertThat(station.act("format").failure().table()).as("its results unread").isEqualTo(Map.of("why", "limit", "of", "actions", "max", results.capacity()));
		assertThat(bay.paid).as("refused: free").isEqualTo(paid);
		station.accepting(false);
		assertThat(station.act("format").failed()).as("no program runs: nobody's results").isFalse();
		station.accepting(true);
		bay.disks.remove(DiskStation.TARGET);
		assertThat(station.format(args()).failed()).as("refused: no action, no result").isTrue();
		assertThat(station.act("format").failed()).isTrue();
		assertThat(Reads.waiting(station)).isFalse();
		disk.retire();
	}

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	private Disk disk(String name) {
		Disk disk = new Disk(DiskTier.TIER_1, world.resolve(name));
		disk.mkdir(args("/home"));
		return disk;
	}

	@Test
	void itInstallsUpdatesFormatsAndWipesItsDisk() {
		Disk disk = disk("t");
		bay.disks.put(DiskStation.TARGET, disk);
		assertThat(station.install(args()).failed()).isFalse();
		assertThat(world.resolve("t/home")).as("formatted first").doesNotExist();
		assertThat(world.resolve("t/init.lua")).hasContent("mcos");
		disk.mkdir(args("/mine"));
		assertThat(station.update(args()).failed()).isFalse();
		assertThat(world.resolve("t/init.lua")).hasContent("mcos updated");
		assertThat(world.resolve("t/mine")).as("an update leaves the rest").exists();
		assertThat(station.wipe(args()).failed()).isFalse();
		assertThat(disk.getMode(args()).first()).isEqualTo(Disk.RAW);
		assertThat(station.format(args()).failed()).isFalse();
		assertThat(disk.getMode(args()).first()).isEqualTo(Disk.HFS);
		disk.retire();
	}

	@Test
	void anActionNeedsADiskAndPowerAndACloneASource() {
		assertThat(station.format(args()).failure().table()).isEqualTo(java.util.Map.of("why", "fault", "condition", "missing", "part", "destination", "message", "storage disk target required"));
		Disk disk = disk("p");
		bay.disks.put(DiskStation.TARGET, disk);
		assertThat(station.clone(args()).failure().table()).isEqualTo(java.util.Map.of("why", "fault", "condition", "missing", "part", "source", "message", "source disk required"));
		bay.powered = false;
		Result unpowered = station.format(args());
		assertThat(unpowered.failure().table()).isEqualTo(java.util.Map.of("why", "fault", "condition", "missing", "part", "power", "message", "power required"));
		assertThat(world.resolve("p/home")).as("nothing done").exists();
		disk.retire();
	}

	/** An action refused costs nothing, and says why before power; one begun is paid in full first, failed part way too (the user's). */
	@Test
	void anActionRefusedIsFreeAndOneBegunIsPaidInFull() {
		int cost = com.payonel.modularcomputers.config.ModConfig.costs().diskStationAction();
		assertThat(cost).isPositive();
		Disk target = disk("small");
		Disk source = new Disk(DiskTier.TIER_3, world.resolve("big"));
		source.format(Disk.RAW); // (a raw disk's clone needs a target as big)
		bay.disks.put(DiskStation.TARGET, target);
		bay.disks.put(DiskStation.SOURCE, source);
		assertThat(station.clone(args()).failure().table()).isEqualTo(Map.of("why", "limit", "of", "disk", "max", (long) DiskTier.TIER_1.bytes()));
		bay.powered = false;
		assertThat(station.clone(args()).error()).as("what can't be done says so, power or none").isEqualTo("limit");
		bay.powered = true;
		target.readOnly(true);
		assertThat(station.format(args()).error()).isEqualTo("denied");
		target.readOnly(false);
		assertThat(bay.paid).as("none of them paid for").isZero();
		bay.copyFails = true;
		assertThat(station.update(args()).failed()).as("taken: how it went is its result").isFalse();
		assertThat(bay.paid).as("failed part way: paid all the same").isEqualTo(cost);
		bay.copyFails = false;
		bay.paid = 0;
		assertThat(station.wipe(args()).failed()).isFalse();
		assertThat(bay.paid).as("done, paid once").isEqualTo(cost);
		assertThat(station.update(args()).error()).as("a raw disk has no files").isEqualTo("denied");
		assertThat(bay.paid).isEqualTo(cost);
		target.retire();
		source.retire();
	}

	@Test
	void itClonesItsSourceOntoItsDisk() {
		Disk source = disk("s");
		Disk target = new Disk(DiskTier.TIER_1, world.resolve("c"));
		source.readOnly(true); // (as the station has it)
		bay.disks.put(DiskStation.SOURCE, source);
		bay.disks.put(DiskStation.TARGET, target);
		assertThat(station.clone(args()).failed()).isFalse();
		assertThat(world.resolve("c/home")).isDirectory();
		source.retire();
		target.retire();
	}

	@Test
	void anActionIsItsMethodAndGetSaysWhatsInIt() {
		bay.disks.put(DiskStation.TARGET, disk("g"));
		assertThat(station.wipe(args()).failed()).isFalse();
		@SuppressWarnings("unchecked")
		Map<String, Object> state = (Map<String, Object>) station.get(args()).first();
		assertThat(state).doesNotContainKey(DiskStation.SOURCE);
		@SuppressWarnings("unchecked")
		Map<String, Object> target = (Map<String, Object>) state.get(DiskStation.TARGET);
		assertThat(target).containsEntry("mode", Disk.RAW).containsEntry("tier", 1L);
		bay.disks.get(DiskStation.TARGET).retire();
	}

	/** A disk with no label says so with "" (the field dictionary's: every field always there), one with one its label. */
	@Test
	void aDiskWithNoLabelHasAnEmptyOne() {
		bay.disks.put(DiskStation.TARGET, disk("h"));
		Disk named = disk("i");
		named.labelIn(new com.payonel.modularcomputers.bus.Label(() -> "backups", null));
		bay.disks.put(DiskStation.SOURCE, named);
		@SuppressWarnings("unchecked")
		Map<String, Map<String, Object>> state = (Map<String, Map<String, Object>>) station.get(args()).first();
		assertThat(state.get(DiskStation.TARGET)).containsEntry("label", "");
		assertThat(state.get(DiskStation.SOURCE)).containsEntry("label", "backups");
		bay.disks.values().forEach(Disk::retire);
	}

	/** An action by a name it doesn't have is the host's bug (only its menu asks, and only for its buttons): nothing done. */
	@Test
	void anActionItDoesntHaveIsTheHostsBug() {
		bay.disks.put(DiskStation.TARGET, disk("j"));
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> station.act("frobnicate")).isInstanceOf(IllegalArgumentException.class);
		assertThat(Files.exists(world.resolve("j").resolve("home"))).as("nothing done").isTrue();
		bay.disks.get(DiskStation.TARGET).retire();
	}
}
