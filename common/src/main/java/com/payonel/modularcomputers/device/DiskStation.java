package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.bus.InterruptLine;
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
 * file calls it), the same as its GUI's buttons; each costs power, the bus's or its battery's. As any
 * action, its call answers a number and how it went is in {@code actions}, a button's too (the user's: a
 * click is another way to give an action), as well as in its GUI. The host does the work as it's given (milliseconds), so it's never busy.
 * Disks go in and come out by hand, in its GUI.
 */
public final class DiskStation implements Device, Buffered {
	public static final String TARGET = "target";
	public static final String SOURCE = "source";
	/** What's missing for an action (a {@link Buffered#FAULT}'s part): its target disk, the one it writes; a clone's source. */
	public static final String MISSING_DESTINATION = "destination";
	public static final String MISSING_SOURCE = "source";
	/** The image a disk gets when it's installed or updated: mcos. */
	public static final String IMAGE = "mcos";
	private static final String FORMAT = "format";
	private static final String WIPE = "wipe";
	private static final String CLONE = "clone";
	private static final String INSTALL = "install";
	private static final String UPDATE = "update";
	/** The actions, its methods (and the GUI's buttons). */
	public static final List<String> ACTIONS = List.of(FORMAT, WIPE, CLONE, INSTALL, UPDATE);

	/** What its block does for it: its slots, its power, the world. */
	public interface Bay {
		/** The disk in a slot ({@link #TARGET}, {@link #SOURCE}), or null. */
		Disk disk(String which);

		/** Pays for an action: the bus's power when it has some, else its battery's; false: neither has enough. */
		boolean pay(int cost);

		/** Copies an image's files into a disk's folder (over what's there, when {@code replace}): what it wrote. */
		List<Path> copyImage(String image, Path folder, boolean replace);
	}

	private final BusPower power = new BusPower(() -> com.payonel.modularcomputers.config.ModConfig.draws().diskStation());
	private final Bay bay;
	private final InterruptLine line = new InterruptLine();
	private final DeviceQueues queues = new DeviceQueues(DeviceType.DISK_STATION, line, this::changed, () -> this.accepting)
		.withActions("how each action went: {seq, event (the method), action (the number its call gave), ok = true}; or ok = false, a fault (why, condition, part, message), and its call");
	private boolean accepting;
	private Runnable onChange = () -> {
	};

	public DiskStation(Bay bay) {
		this.bay = bay;
	}

	@Override
	public BusPower power() {
		return power;
	}

	/** Where its label lives (its block's name). */
	private com.payonel.modularcomputers.bus.Label label = com.payonel.modularcomputers.bus.Label.NONE;

	/** Where its label lives. */
	public void labelIn(com.payonel.modularcomputers.bus.Label label) {
		this.label = label;
	}

	@Override
	public com.payonel.modularcomputers.bus.Label labelHome() {
		return label;
	}

	@Override
	public DeviceType type() {
		return DeviceType.DISK_STATION;
	}

	private static Arguments none() {
		return new Arguments(List.of());
	}

	/**
	 * Takes an action: null, and it's paid for in full, before it starts (the user's: one that fails part
	 * way stays paid); or why it can't be done, free, nothing changed.
	 */
	private Result refused(String action) {
		Disk source = bay.disk(SOURCE);
		if (action.equals(CLONE) && source == null) {
			return Buffered.missing(MISSING_SOURCE);
		}
		Disk target = bay.disk(TARGET);
		if (target == null) {
			return Buffered.missing(MISSING_DESTINATION);
		}
		Result can = switch (action) {
			case CLONE -> target.canCloneFrom(source);
			case UPDATE -> target.canCopyIn();
			default -> target.canFormat();
		};
		if (can.failed()) {
			return can;
		}
		return bay.pay(com.payonel.modularcomputers.config.ModConfig.costs().diskStationAction()) ? null : Buffered.missing(MISSING_POWER);
	}

	/** Does an action that was taken. */
	private Result work(String action) {
		Disk target = bay.disk(TARGET);
		return switch (action) {
			case FORMAT -> target.format(Disk.HFS);
			case WIPE -> target.format(Disk.RAW);
			case CLONE -> target.cloneFrom(bay.disk(SOURCE));
			case INSTALL -> {
				Result formatted = target.format(Disk.HFS);
				yield formatted.failed() ? formatted : target.copyIn(folder -> bay.copyImage(IMAGE, folder, false));
			}
			case UPDATE -> target.copyIn(folder -> bay.copyImage(IMAGE, folder, true));
			default -> throw new IllegalArgumentException(action);
		};
	}

	/** A program's action: refused, or its number, its result in {@code actions}. */
	private Result start(String action) {
		Result refused = refused(action);
		return refused != null ? refused : queues.atOnce(action, List.of(), () -> work(action));
	}

	@Method(doc = "format(): a standard filesystem on its disk (hfs), empty: everything on it is gone. Returns its number, its result in actions")
	public Result format(Arguments args) {
		return start(FORMAT);
	}

	@Method(doc = "wipe(): its disk without a filesystem (raw, read and written by offset): everything on it is gone. Returns its number, its result in actions")
	public Result wipe(Arguments args) {
		return start(WIPE);
	}

	@Method(doc = "clone(): its disk becomes a copy of the source disk (its mode and contents); refused when they don't fit. Returns its number, its result in actions")
	public Result clone(Arguments args) {
		return start(CLONE);
	}

	@Method(doc = "install(): its disk formatted, then mcos copied onto it (the mod's latest). Returns its number, its result in actions")
	public Result install(Arguments args) {
		return start(INSTALL);
	}

	@Method(doc = "update(): mcos's files on its disk written over with the mod's latest (/etc too); everything else left. Returns its number, its result in actions")
	public Result update(Arguments args) {
		return start(UPDATE);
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

	/**
	 * A GUI button's action, by its name (its menu takes only the buttons it has, so any other is the host's
	 * bug): an action as a program's, with a number and its result in {@code actions}, refused while that's
	 * full (as the board refuses a program's). Returns how it went, for its GUI.
	 */
	public Result act(String action) {
		if (!ACTIONS.contains(action)) {
			throw new IllegalArgumentException("not a Disk Station action: " + action);
		}
		var results = queues.queue(com.payonel.modularcomputers.bus.DeviceQueue.ACTIONS);
		if (results.full()) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.limit(results.name(), results.capacity()));
		}
		Result refused = refused(action);
		if (refused != null) {
			return refused;
		}
		Result[] went = new Result[1];
		queues.atOnce(action, List.of(), () -> went[0] = work(action));
		return went[0];
	}

	// ---- its results --------------------------------------------------------------------------

	@Override
	public java.util.Set<String> free() {
		return java.util.Set.of("get");
	}

	@Override
	public java.util.Set<String> actions() {
		return java.util.Set.copyOf(ACTIONS);
	}

	/** Never: an action is done as it's given. */
	@Override
	public boolean busy() {
		return false;
	}

	@Override
	public String refusal(String method) {
		return null;
	}

	@Override
	public List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	private void changed() {
		onChange.run();
	}

	@Override
	public void onChange(Runnable changed) {
		this.onChange = changed;
	}

	@Override
	public void accepting(boolean accepting) {
		this.accepting = accepting;
		if (!accepting) {
			queues.clear();
		}
	}

	/** What it holds stays, its program's ({@link Device#suspend}). */
	@Override
	public void suspend() {
		accepting = false;
		queues.suspend();
	}

	@Override
	public boolean kept() {
		return queues.kept();
	}

	@Override
	public com.payonel.modularcomputers.bus.LastBus lastBus() {
		return queues.lastBus();
	}

	/** Its results waiting: a save isn't a power cut. */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
	}
}
