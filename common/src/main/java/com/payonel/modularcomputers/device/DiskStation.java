package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A Disk Station on the bus (user design): a dock for disks, to format, wipe, clone and install
 * them without crafting a disk alone, as a drive duplicator does. Its target disk is the one it works
 * on; its source, optional, is only read (a write blocker's role, as forensic docks have), for
 * cloning. Both are on the bus too, beside it. Every action is a method (a line written to its
 * file calls it), the same as its GUI's buttons; each costs power, the bus's or its battery's.
 * Disks go in and come out by hand, in its GUI.
 */
public final class DiskStation implements Device {
	public static final String TARGET = "target";
	public static final String SOURCE = "source";
	/** What's missing for an action (a {@link Buffered#FAULT}'s part): its target disk, the one it writes; a clone's source. */
	public static final String MISSING_DESTINATION = "destination";
	public static final String MISSING_SOURCE = "source";
	/** The image a disk gets when it's installed or updated: mcos. */
	public static final String IMAGE = "mcos";
	/** The actions, its methods (and the GUI's buttons). */
	public static final List<String> ACTIONS = List.of("format", "wipe", "clone", "install", "update");

	/** What its block does for it: its slots, its power, the world. */
	public interface Bay {
		/** The disk in a slot ({@link #TARGET}, {@link #SOURCE}), or null. */
		Disk disk(String which);

		/** Whether it can pay for an action: the bus has power, or its battery enough. */
		boolean affords(int cost);

		/** Pays for an action it {@link #affords}, done: the bus's power when it has some, else its battery's. */
		void pay(int cost);

		/** Copies an image's files into a disk's folder (over what's there, when {@code replace}): what it wrote. */
		List<Path> copyImage(String image, Path folder, boolean replace);
	}

	private final BusPower power = new BusPower(() -> com.payonel.modularcomputers.config.ModConfig.draws().diskStation());
	private final Bay bay;

	public DiskStation(Bay bay) {
		this.bay = bay;
	}

	@Override
	public BusPower power() {
		return power;
	}

	@Override
	public DeviceType type() {
		return DeviceType.DISK_STATION;
	}

	private static Arguments none() {
		return new Arguments(List.of());
	}

	/**
	 * Runs an action on the target disk: refused if {@code check} says it can't be done, or there's no power for
	 * it, and paid for once it's done, so one refused, or failed part way, costs nothing (the user's).
	 */
	private Result onTarget(java.util.function.Function<Disk, Result> check, java.util.function.Function<Disk, Result> action) {
		Disk target = bay.disk(TARGET);
		if (target == null) {
			return Buffered.missing(MISSING_DESTINATION);
		}
		Result can = check.apply(target);
		if (can.failed()) {
			return can;
		}
		int cost = com.payonel.modularcomputers.config.ModConfig.costs().diskStationAction();
		if (!bay.affords(cost)) {
			return Buffered.missing(Buffered.MISSING_POWER);
		}
		Result done = action.apply(target);
		if (!done.failed()) {
			bay.pay(cost);
		}
		return done;
	}

	@Method(doc = "format(): a standard filesystem on its disk (hfs), empty: everything on it is gone")
	public Result format(Arguments args) {
		return onTarget(Disk::canFormat, disk -> disk.format(Disk.HFS));
	}

	@Method(doc = "wipe(): its disk without a filesystem (raw, read and written by offset): everything on it is gone")
	public Result wipe(Arguments args) {
		return onTarget(Disk::canFormat, disk -> disk.format(Disk.RAW));
	}

	@Method(doc = "clone(): its disk becomes a copy of the source disk (its mode and contents); refused when they don't fit")
	public Result clone(Arguments args) {
		Disk source = bay.disk(SOURCE);
		if (source == null) {
			return Buffered.missing(MISSING_SOURCE);
		}
		return onTarget(disk -> disk.canCloneFrom(source), disk -> disk.cloneFrom(source));
	}

	@Method(doc = "install(): its disk formatted, then mcos copied onto it (the mod's latest)")
	public Result install(Arguments args) {
		return onTarget(Disk::canFormat, disk -> {
			Result formatted = disk.format(Disk.HFS);
			return formatted.failed() ? formatted : disk.copyIn(folder -> bay.copyImage(IMAGE, folder, false));
		});
	}

	@Method(doc = "update(): mcos's files on its disk written over with the mod's latest (/etc too); everything else left")
	public Result update(Arguments args) {
		return onTarget(Disk::canCopyIn, disk -> disk.copyIn(folder -> bay.copyImage(IMAGE, folder, true)));
	}

	@Method(doc = "get(): {target = disk, source = disk} (a disk: {tier, mode, used, capacity, label: \"\" for none}, or nothing for an empty slot)")
	public Result get(Arguments args) {
		Map<String, Object> state = new LinkedHashMap<>();
		for (String which : List.of(TARGET, SOURCE)) {
			Disk disk = bay.disk(which);
			if (disk != null) {
				Map<String, Object> about = new LinkedHashMap<>();
				about.put("tier", (long) disk.tier().ordinal() + 1);
				about.put("mode", disk.getMode(none()).first());
				about.put("used", disk.getUsed(none()).first());
				about.put("capacity", disk.getCapacity(none()).first());
				about.put("label", disk.label() != null ? com.payonel.modularcomputers.runtime.ProgramText.bytes(disk.label()) : ""); // (always there: "" for none; text, as the program's UTF-8)
				state.put(which, about);
			}
		}
		return Result.ok(state);
	}

	/** An action by its name (a GUI button's: its menu takes only the buttons it has, so any other is the host's bug). */
	public Result act(String action) {
		Arguments none = none();
		return switch (action) {
			case "format" -> format(none);
			case "wipe" -> wipe(none);
			case "clone" -> clone(none);
			case "install" -> install(none);
			case "update" -> update(none);
			default -> throw new IllegalArgumentException("not a Disk Station action: " + action);
		};
	}
}
