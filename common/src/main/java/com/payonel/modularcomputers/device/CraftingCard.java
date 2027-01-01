package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A crafting card (user design, 2026-10-24): storage, its first {@link #GRID} slots a 3x3
 * crafting grid and the rest ({@link #STORAGE}) where what it crafts goes, on the card itself (its
 * item), so it goes where the card goes. In any computer a player crafts with it by hand, in its tab
 * of the computer's view; its methods need robotics (a robot's arms to work it): in a computer
 * without, each fails (a fault: robotics missing, {@link #MISSING_ROBOTICS}). Its commands wait for its robot's moves to end (they
 * work where it is: the user's), and a craft's start costs its robot nothing: the craft is then the
 * card's, taking {@link #CRAFT_TICKS}, the card busy and its robot free (the user's, 2026-10-28), so
 * two cards craft side by side. What it crafts goes to its storage,
 * and with no room there the craft fails. It also moves items between its slots, the robot's hand,
 * containers round the robot and the world (picking up, dropping). A {@link Bench} does the work
 * on the items; the card does the asking, the timing and the telling.
 */
public final class CraftingCard extends Card implements Buffered {
	/** The crafting grid's slots (1 to 9, its rows left to right, top to bottom), and the storage's after them (10 on). */
	public static final int GRID = 9;
	/** Its storage's slots: fixed, not a setting, as the card's panel (its tab in a computer's view, {@code CaseMenu}) is drawn for this many, four rows of four under its grid. */
	public static final int STORAGE = 16;
	public static final int SLOTS = GRID + STORAGE;
	/** How long a craft takes, in ticks: its robot's hands at the grid, as quick as a player's click at a crafting table. */
	public static final int CRAFT_TICKS = 1;
	public static final String IDLE = "idle";
	public static final String CRAFTING = "crafting";

	/** What works the card's items: its storage, the robot holding it, the world round it. */
	public interface Bench {
		/** Whether a robot's robotics is there to work it. */
		boolean robotics();

		/** What its slots hold: those with something in, each an item's table and its slot. */
		Result list();

		/** Crafts once from its grid, what it makes into its storage: {name, count}, or false and why (no_space: and what it would have made, its name). */
		Result craft();

		/** Moves up to {@code count} from one of its slots to another: how many went. */
		Result move(int from, int to, int count);

		/** Swaps one of its slots with the robot's hand. */
		Result equip(int slot);

		/** Picks up the items lying round the robot into its storage: how many. */
		Result pickup();

		/**
		 * Drops up to {@code count} from a slot ({@code slot} 0: all its storage) at {@code face}: into
		 * the container there first, the rest into the world: how many went into the world.
		 */
		Result drop(String face, int slot, int count);

		/**
		 * Puts up to {@code count} from a slot (0: all its storage) into the container at {@code face}
		 * (its slot {@code to}, from 1; 0: where they fit): true and 0 when none of it is left, else
		 * false and how many are (or false and why: no container).
		 */
		Result store(String face, int slot, int count, int to);

		/**
		 * Takes up to {@code count} from the container at {@code face} (its {@code slot}, from 1; 0:
		 * the first it can) into its slot {@code to} (0: where they fit in its storage): how many.
		 */
		Result take(String face, int slot, int count, int to);

		/** The robotics of the robot it's in (null: none): its actions are that robot's commands. */
		default RoboticsDevice robot() {
			return null;
		}
	}

	private final InterruptLine line = new InterruptLine();
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.CRAFTING, line, this::changed, this::isAccepting)
		.withActions("how each craft went: {seq, event = \"craft\", action = the number its call answered, ok, result = {name, count}, or why and its fields, and its call}");
	private final BusPower power = new BusPower(0);
	/** In nothing that works it (a case's card, before its holder gives it one): no robotics. */
	private Bench bench = new Bench() {
		@Override
		public boolean robotics() {
			return false;
		}

		@Override
		public Result list() {
			return none();
		}

		@Override
		public Result craft() {
			return none();
		}

		@Override
		public Result move(int from, int to, int count) {
			return none();
		}

		@Override
		public Result equip(int slot) {
			return none();
		}

		@Override
		public Result pickup() {
			return none();
		}

		@Override
		public Result drop(String face, int slot, int count) {
			return none();
		}

		@Override
		public Result store(String face, int slot, int count, int to) {
			return none();
		}

		@Override
		public Result take(String face, int slot, int count, int to) {
			return none();
		}

		private Result none() {
			return Buffered.missing(MISSING_ROBOTICS); // (never reached: with no robotics, every method fails before it asks)
		}
	};
	/** Crafts still to make, of those asked for; the crafts done so far (its call's progress), and the items they made. */
	private int toCraft;
	private int crafts;
	private int crafted;
	/** The last command the board gave it and its arguments (the board's {@link #called}), and the craft under way's. */
	private String calledMethod;
	private java.util.List<Object> calledArgs = java.util.List.of();
	private java.util.List<Object> craftArgs = java.util.List.of();

	@Override
	public void called(String method, java.util.List<Object> args) {
		calledMethod = method;
		calledArgs = DeviceQueues.given(args);
	}

	private String craftedName;
	/** Ticks until the craft under way is done. */
	private int ticksLeft;

	public CraftingCard() {
		super(CardKind.CRAFTING);
	}

	/** What works its items. */
	public void benchIn(Bench bench) {
		this.bench = bench;
	}

	public Bench bench() {
		return bench;
	}

	/**
	 * Each server tick while it's powered: a craft under way goes on, and when its time is up, it's
	 * made. A field holding its robot doesn't pause it: a field holds robotics only (the user's).
	 */
	public void tick() {
		if (toCraft == 0) {
			return;
		}
		if (--ticksLeft > 0) {
			return;
		}
		Result made = bench.craft();
		if (made.failed()) {
			finish(made.error(), made.failure()); // (no_space: what it would have made, no room for it; a fault: what's wrong)
			return;
		}
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().craft());
		Map<?, ?> item = (Map<?, ?>) made.first();
		craftedName = String.valueOf(item.get("name"));
		crafted += ((Number) item.get("count")).intValue();
		crafts++;
		if (--toCraft > 0) {
			ticksLeft = CRAFT_TICKS;
		} else {
			finish(null, null);
		}
	}

	/** The craft under way ended: done (no why), or why not ({@code failure}, the bench's, in its own shape; none for a stop). */
	private void finish(String why, com.payonel.modularcomputers.runtime.Failure failure) {
		Map<String, Object> result = new LinkedHashMap<>();
		if (craftedName != null) {
			result.put("name", craftedName);
		}
		result.put("count", (long) crafted);
		Map<String, Object> call = DeviceQueues.call(craftArgs, (long) crafts); // (its call: its count asked, the crafts done)
		toCraft = 0;
		crafts = 0;
		crafted = 0;
		craftedName = null;
		changed();
		if (STOPPED.equals(why)) {
			queues.stopped("craft", call);
		} else if (MISSING_INPUTS.equals(why)) {
			queues.missingInputs("craft", String.valueOf(result.getOrDefault("name", "")), call);
		} else if (NO_SPACE.equals(why)) {
			queues.noSpace("craft", String.valueOf(failure.get("name")), call);
		} else if (FAULT.equals(why)) {
			queues.fault("craft", failure, call);
		} else if (why == null) {
			queues.ended("craft", result);
		} else {
			throw new IllegalArgumentException("a craft's end has no shape for " + why); // (each why its own method, the user's)
		}
	}

	/** Its events, what its slots hold and its stop are free (they're the card's own); each other method is a command. */
	@Override
	public java.util.Set<String> free() {
		return java.util.Set.of("list", "stop");
	}

	/**
	 * Why it can't take {@code method} now: busy while it crafts, else what its robot says (busy, held;
	 * its face actions are where the robot is, so off its plan it goes back first). Its robot is what
	 * works it (the actor, the user's: a case has none, so its methods fail there), so a field holding
	 * the robot holds every command the card is given; a craft under way is the card's, and goes on.
	 * In a case, nothing here: its methods fail, no robotics.
	 */
	/** Its robot's drift: a refusal drifted is its robot's (the robot works its items). */
	@Override
	public Map<String, Object> drift() {
		RoboticsDevice robot = bench.robot();
		return robot != null ? robot.drift() : Buffered.super.drift();
	}

	@Override
	public java.util.Set<String> actions() {
		return java.util.Set.of("craft");
	}

	@Override
	public String refusal(String method) {
		RoboticsDevice robot = bench.robot();
		if (robot == null) {
			return null;
		}
		if (toCraft > 0) {
			return BUSY;
		}
		return robot.refusal(method);
	}

	@Override
	public String waitsFor() {
		RoboticsDevice robot = bench.robot();
		return toCraft > 0 || robot == null ? com.payonel.modularcomputers.bus.DeviceQueue.ACTIONS : robot.waitsFor();
	}

	/** Refused for its robot's sake (its moves), the robot's news ends the wait; refused while it crafts, its own. */
	@Override
	public Object blocker(String method) {
		return toCraft > 0 ? null : bench.robot();
	}

	/** A craft under way. */
	@Override
	public boolean busy() {
		return toCraft > 0;
	}

	/** What it's doing now. */
	public String state() {
		return toCraft > 0 ? CRAFTING : IDLE;
	}

	private Result needsRobotics() {
		return bench.robotics() ? null : Buffered.missing(MISSING_ROBOTICS);
	}

	@Method(doc = "list(): what its slots hold: a list of those with something in, each {slot, name, count, ...} (1 to 9 its crafting grid, 10 to 25 its storage)")
	public Result list(Arguments args) {
		Result no = needsRobotics();
		return no != null ? no : bench.list();
	}

	@Method(doc = "craft([count]): crafts what its grid makes, count times (1), what it makes going to its storage. An action: once its robot's moves end it starts, its number at once, its robot free and the card busy until its result (craft, ok, result {name, count}: what it made, or not and why, with its call {args, progress: the crafts done}: missing_inputs, its grid makes nothing (empty, or no recipe matches), name what its crafts made (\"\": none), no_space, no room for what it makes, name that, stopped), or false and why")
	public Result craft(Arguments args) {
		Result no = needsRobotics();
		if (no != null) {
			return no;
		}
		int count = args.count() > 0 ? count(args, 0) : 1;
		String refused = refusal("craft"); // (after its robot's moves; its start costs the robot nothing, the user's)
		if (refused != null) { // (the board refuses it first, naming whose news ends the wait: here it's the host's bug)
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.internalError(type().name().toLowerCase(java.util.Locale.ROOT),
				new IllegalStateException("craft given while " + refused)));
		}
		toCraft = count;
		craftArgs = "craft".equals(calledMethod) ? calledArgs : java.util.List.of();
		crafts = 0;
		crafted = 0;
		ticksLeft = CRAFT_TICKS;
		long number = queues.begin();
		changed();
		return Result.ok(number);
	}

	@Method(doc = "stop(): ends a craft under way at once (its result: craft, not ok, stopped, with how many it made); never waits: true")
	public Result stop(Arguments args) {
		if (toCraft > 0) {
			finish(STOPPED, null);
		}
		return Result.ok(true);
	}

	@Method(doc = "move(from, to[, count]): moves items from one of its slots to another (all, or count): how many went")
	public Result move(Arguments args) {
		Result no = needsRobotics();
		if (no != null) {
			return no;
		}
		return power.paid(bench.move(slot(args, 0), slot(args, 1), args.count() > 2 ? count(args, 2) : Integer.MAX_VALUE), com.payonel.modularcomputers.config.ModConfig.costs().craftingMove());
	}

	@Method(doc = "equip(slot): swaps one of its slots with what the robot holds")
	public Result equip(Arguments args) {
		Result no = needsRobotics();
		if (no != null) {
			return no;
		}
		return power.paid(bench.equip(slot(args, 0)), com.payonel.modularcomputers.config.ModConfig.costs().craftingMove());
	}

	@Method(doc = "pickup(): picks up the items lying round the robot (within a block and a half) into its storage: how many")
	public Result pickup(Arguments args) {
		Result no = needsRobotics();
		if (no != null) {
			return no;
		}
		return power.paid(bench.pickup(), com.payonel.modularcomputers.config.ModConfig.costs().craftingMove());
	}

	/** Where a drop goes when no face is given: below the robot (the user's: as a hopper under it catches). */
	public static final String DROP_FACE = "down";
	/** Where a container is when no face is given: in front of the robot. */
	public static final String CONTAINER_FACE = "front";

	@Method(doc = "drop([face][, slot[, count]]): drops items at a face of the robot (front, back, left, right, up or down; below when none is given): from a slot (all, or count), or with none, everything in its storage (not its grid); a container there is filled first, the rest go into the world: how many went into the world")
	public Result drop(Arguments args) {
		Result no = needsRobotics();
		if (no != null) {
			return no;
		}
		int at = faceGiven(args) ? 1 : 0;
		String face = at == 1 ? face(args, 0) : DROP_FACE;
		return power.paid(bench.drop(face, given(args, at) ? slot(args, at) : 0, given(args, at + 1) ? count(args, at + 1) : Integer.MAX_VALUE), com.payonel.modularcomputers.config.ModConfig.costs().craftingMove());
	}

	@Method(doc = "store([face][, from[, count[, to]]]): puts items into the container at a face of the robot (in front when none is given): from one of its slots (all, or count), or with none, everything in its storage (not its grid); into the container's slot to, or where they fit: true, 0 when none of it is left; false and how many are, when there's no room; or false and why ({why = \"not_found\", kind = \"container\", value = the face}, or kind = \"slot\", value = to)")
	public Result store(Arguments args) {
		Result no = needsRobotics();
		if (no != null) {
			return no;
		}
		int at = faceGiven(args) ? 1 : 0;
		String face = at == 1 ? face(args, 0) : CONTAINER_FACE;
		return power.paid(bench.store(face, given(args, at) ? slot(args, at) : 0, given(args, at + 1) ? count(args, at + 1) : Integer.MAX_VALUE,
			given(args, at + 2) ? count(args, at + 2) : 0), com.payonel.modularcomputers.config.ModConfig.costs().craftingMove());
	}

	@Method(doc = "take([face][, from[, count[, to]]]): takes items from the container at a face of the robot (in front when none is given): from its slot from, or the first it can; all, or count; into its own slot to (its grid's too), or where they fit in its storage: how many came; or false and why ({why = \"not_found\", kind = \"container\", value = the face}, or kind = \"slot\", value = from)")
	public Result take(Arguments args) {
		Result no = needsRobotics();
		if (no != null) {
			return no;
		}
		int at = faceGiven(args) ? 1 : 0;
		String face = at == 1 ? face(args, 0) : CONTAINER_FACE;
		return power.paid(bench.take(face, given(args, at) ? count(args, at) : 0, given(args, at + 1) ? count(args, at + 1) : Integer.MAX_VALUE,
			given(args, at + 2) ? slot(args, at + 2) : 0), com.payonel.modularcomputers.config.ModConfig.costs().craftingMove());
	}

	/** Whether its first argument is a face (a name: slots and counts are numbers). */
	private static boolean faceGiven(Arguments args) {
		return args.count() > 0 && args.get(0) instanceof String;
	}

	private static boolean given(Arguments args, int n) {
		return args.count() > n && args.get(n) != null;
	}

	/** One of its slots, argument {@code n}: 1 to {@link #SLOTS}. */
	private static int slot(Arguments args, int n) {
		double value = args.checkNumber(n);
		if (value < 1 || value > SLOTS || value != Math.floor(value)) {
			throw new Arguments.ArgumentError(n + 1, args.get(n), "slot"); // (1 to SLOTS)
		}
		return (int) value;
	}

	private static int count(Arguments args, int n) {
		double value = args.checkNumber(n);
		if (value < 1 || value != Math.floor(value)) {
			throw new Arguments.ArgumentError(n + 1, args.get(n), "count"); // (1 or more)
		}
		return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
	}

	private static String face(Arguments args, int n) {
		Object name = args.get(n);
		if (!(name instanceof String face) || !RoboticsDevice.FACES.contains(face)) {
			throw new Arguments.ArgumentError(n + 1, name, "face");
		}
		return face;
	}

	@Override
	public BusPower power() {
		return power;
	}

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	/** It stopped taking data: its events go, and a craft under way stops. */
	@Override
	protected void dropData() {
		queues.clear();
		toCraft = 0; // (a fresh start: an old program's craft isn't the next one's)
		crafts = 0;
		crafted = 0;
		craftedName = null;
	}

	@Override
	public void suspend() {
		super.suspend();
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

	@Override
	public void powerOff() {
		dropData();
	}

	/** Its events waiting, and a craft under way: how many are left, done and of what, and its call (it goes on after a load, the user's). */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		if (toCraft > 0) {
			saved.put("toCraft", (long) toCraft);
			saved.put("crafts", (long) crafts);
			saved.put("crafted", (long) crafted);
			if (craftedName != null) {
				saved.put("name", craftedName);
			}
			saved.put("args", new java.util.ArrayList<>(craftArgs));
		}
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
		toCraft = saved.get("toCraft") instanceof Number n ? n.intValue() : 0;
		crafts = saved.get("crafts") instanceof Number n ? n.intValue() : 0;
		crafted = saved.get("crafted") instanceof Number n ? n.intValue() : 0;
		craftedName = saved.get("name") instanceof String name ? name : null;
		craftArgs = saved.get("args") instanceof java.util.List<?> args ? java.util.List.copyOf(new java.util.ArrayList<Object>(args)) : java.util.List.of();
		if (toCraft > 0) {
			ticksLeft = CRAFT_TICKS; // (its next craft a tick on, as it was going)
		}
	}
}
