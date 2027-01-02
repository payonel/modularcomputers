package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An energy field card (user design, 2026-10-24): it suspends a creature or an item in a sphere of
 * energy, where it can't act (it falls in place: no moving, attacking or reacting), moves it, and lets
 * it go. It never moves blocks. Positions are in its computer's frame: {@code forward} out of its
 * front, {@code right}, {@code up} (a block's own right, as every face is; a
 * robot's its own), so a program written for one computer works however it's turned. The
 * field stays within {@link #RANGE} of its computer, but a robot holding itself carries the card
 * with it: in a golem it's how it flies. Holding costs power each tick, a move each block; without
 * power, or with no program running, it lets go. A {@link Projector} does the work in the world.
 * <p>
 * It's buffered ({@link Buffered}): {@code capture}, {@code move} and {@code release} are commands
 * (a release waits for a move under way, the user's: one door, a stop is a stop); a move, by so much
 * ({@code move}) or to a place ({@code moveTo}), runs until it's arrived or blocked, its end its event. {@code scan}, {@code get}
 * and {@code stop} are free: a stop ends a move under way at once, stopped, holding on; to let go at
 * once, stop then release.
 */
public final class FieldCard extends Card implements Buffered {
	/** How far from its computer it reaches, in blocks: what it finds, holds, and moves to. */
	public static final double RANGE = 16;
	/** A capture out of its reach: a limit, of its reach, its most the blocks it reaches (the user's). */
	public static final com.payonel.modularcomputers.runtime.Result CAPTURE_TOO_FAR =
		com.payonel.modularcomputers.runtime.Result.fail(com.payonel.modularcomputers.runtime.Failure.limit("reach", (long) RANGE));
	/** How near a point given to capture something must be, in blocks. */
	public static final double REACH = 1.5;
	public static final String IDLE = "idle";
	public static final String HOLDING = "holding";
	/** What a field's bad_state is of: its hold, and what a capture needs it to be (one at a time). */
	public static final String HOLD = "hold";
	public static final String EMPTY = "empty";
	/** A move or a release with nothing held: its hold isn't holding. */
	public static final Result NOT_HOLDING = Result.fail(com.payonel.modularcomputers.runtime.Failure.badState(HOLD, "", HOLDING));
	public static final String MOVING = "moving";
	/** Its moves, by so much and to a place: the methods, and their results' events. */
	private static final String MOVE = "move";
	private static final String MOVE_TO = "moveTo";
	/** What capture takes to hold its own robot. */
	public static final String SELF = "self";

	/** What makes the field in the world, round what the card's computer points it at. */
	public interface Projector {
		/** What's within {@code range} of the computer: {id, name, forward, right, up, distance} each, nearest first. */
		Result scan(double range);

		/**
		 * Holds the entity with this id (from scan), or the nearest within {@link #REACH} of the point
		 * {@code at} (forward, right, up), or its own robot ({@link #SELF}): its name, or false and why.
		 */
		Result capture(String id, double[] at);

		/** Moves the field by this much, in the computer's frame (within its reach: {@link #beyondReach}): true, or false and why. */
		Result move(double forward, double right, double up);

		/** How far what it holds is from a place in the computer's frame, {forward, right, up}: the move that takes its middle there (null: nothing held). */
		default double[] away(double forward, double right, double up) {
			return null;
		}

		/** Whether a move this much would take what it holds past its reach: the face of it that meets its edge, or null (within it). */
		default String beyondReach(double forward, double right, double up) {
			return null;
		}

		/** Whether what it holds is past its reach now: the face of it past the edge, or null (within it, or nothing held). */
		default String outOfReach() {
			return null;
		}

		/** Lets what it holds go. */
		void release();

		/** Stops a move under way, holding what it holds where it is. */
		void stop();

		/** What it holds, last known: {name, id, at = {forward, right, up}} in its computer's frame (null: nothing held). */
		default Map<String, Object> lastKnown() {
			return null;
		}

		/** What it holds isn't loaded now (its hold kept, nothing met): the face a move this way is blocked on; null: it's loaded, or nothing's held. */
		default String unloadedFace(double forward, double right, double up) {
			return null;
		}

		/** What it holds and where, now: {name, id, at = {forward, right, up}} in its computer's frame, or null while it holds nothing. */
		Map<String, Object> where();

		/** Why it's lost what it held (its field gone: lost; out of reach: blocked), or null: asked each tick while it holds. */
		String check();
	}

	private final InterruptLine line = new InterruptLine();
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.FIELD, line, this::changed, this::isAccepting)
		.withActions("how each move went: {seq, event = \"move\" or \"moveTo\", action = the number its call answered, ok, or why and its fields, and its call}")
		.withEvents("its letting go on its own: {seq, event = \"notice\", why = \"lost\", name, id, at} (what it held is gone), {why = \"blocked\", name = \"\", face} (out of its reach: the side of what it held past the edge), or {why = \"fault\", condition = \"missing\", part = \"power\", message}");
	private final BusPower power = new BusPower(0);
	private Projector projector;
	private String state = IDLE;
	/** Blocks moved since last paid for. */
	private double moved;

	public FieldCard() {
		super(CardKind.ENERGY_FIELD);
	}

	/** What makes its fields. */
	public void projectorIn(Projector projector) {
		this.projector = projector;
	}

	private Result noProjector() {
		return projector == null ? Buffered.missing("projector") : null; // (what it needs to project a field: its holder's)
	}

	@Override
	public java.util.Set<String> free() {
		return java.util.Set.of("scan", "get", "stop");
	}

	@Override
	public java.util.Set<String> actions() {
		return java.util.Set.of(MOVE, MOVE_TO);
	}

	@Override
	public String refusal(String method) {
		return busy() ? BUSY : null;
	}

	/** A move under way (its only command that runs over time). */
	@Override
	public boolean busy() {
		return state.equals(MOVING);
	}

	/** Each server tick, powered or not: a field held costs its power, and with none it lets go. */
	public void tick(boolean powered) {
		if (state.equals(IDLE)) {
			return;
		}
		if (!powered) {
			lost(FAULT); // (its power gone: a fault, power missing)
			return;
		}
		String why = projector != null ? projector.check() : null;
		if (why != null) {
			lost(why);
			return;
		}
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().fieldHold());
	}

	/** What it holds moved {@code blocks} (paid for as it goes). */
	public void movedBy(double blocks) {
		moved += blocks;
		if (moved >= 1) {
			power.charge((int) Math.floor(moved) * com.payonel.modularcomputers.config.ModConfig.costs().fieldMove());
			moved -= Math.floor(moved);
		}
	}

	@Method(doc = "scan([range]): what's within range (16 blocks at most) of its computer, nearest first: a list of things, each {kind = \"entity\", name, id, at}: what it is (its registry id: minecraft:pig, an item's name), its own id (for capture), where it is, {forward, right, up} in its computer's frame (forward out of its front); as a robot's scan gives things")
	public Result scan(Arguments args) {
		Result no = noProjector();
		if (no != null) {
			return no;
		}
		double range = args.count() > 0 && args.get(0) != null ? args.checkNumber(0) : RANGE;
		return projector.scan(Math.min(RANGE, Math.max(0, range)));
	}

	@Method(doc = "capture(target | forward[, right[, up]]): suspends a creature or an item in its field, where it can't act: target an id from scan or \"self\" (a robot holding itself), or a point, forward[, right[, up]] in its computer's frame (as move takes it), the nearest within a block and a half of it; what it holds (its name), or false and why")
	public Result capture(Arguments args) {
		Result no = noProjector();
		if (no != null) {
			return no;
		}
		if (!state.equals(IDLE)) {
			Map<String, Object> held = projector.lastKnown();
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.badState(HOLD, held == null ? "" : String.valueOf(held.get("id")), EMPTY)); // (one at a time: what it holds, by its id)
		}
		Result held;
		if (args.get(0) instanceof String id) {
			held = projector.capture(id, null);
		} else {
			held = projector.capture(null, point(args));
		}
		if (!held.failed()) {
			state(HOLDING);
		}
		return held;
	}

	@Method(doc = "move(forward[, right[, up]]): moves its field, and what it holds, by that much in its computer's frame, never through blocks. An action: its number at once (its result: move, ok, or not and why: blocked, with name, the block in the way (\"\" for none: past its reach, or what it holds not loaded), and face, the side of what it holds that met it, in its computer's frame; lost; fault, condition missing, part power, and its message; stopped; each with its call), or false and why it can't start (bad_state: nothing held)")
	public Result move(Arguments args) {
		Result no = noProjector();
		if (no != null) {
			return no;
		}
		if (state.equals(IDLE)) {
			return NOT_HOLDING;
		}
		double[] by = point(args);
		return start(MOVE, by[0], by[1], by[2]);
	}

	@Method(doc = "moveTo(forward[, right[, up]]): moves its field so that the middle of what it holds is at that place in its computer's frame (as get's and scan's at says places; one left out is 0), straight there, never through blocks. An action: its number at once (its result: moveTo, as move's, its call's progress where it got to), or false and why it can't start (bad_state: nothing held)")
	public Result moveTo(Arguments args) {
		Result no = noProjector();
		if (no != null) {
			return no;
		}
		double[] to = point(args);
		double[] by = state.equals(IDLE) ? null : projector.away(to[0], to[1], to[2]);
		return by == null ? NOT_HOLDING : start(MOVE_TO, by[0], by[1], by[2]);
	}

	/** forward[, right[, up]], one left out 0. */
	private static double[] point(Arguments args) {
		return new double[] {args.checkNumber(0), args.count() > 1 ? args.checkNumber(1) : 0, args.count() > 2 ? args.checkNumber(2) : 0};
	}

	/** Starts a move by this much, for {@code method}: its number, or why not. */
	private Result start(String method, double forward, double right, double up) {
		String beyond = projector.beyondReach(forward, right, up); // (past its reach: blocked at once, not moved, the user's; no block to name)
		Result started = beyond != null ? Result.ok(true) : projector.move(forward, right, up);
		if (!started.failed()) {
			moving = method;
			moveArgs = method.equals(calledMethod) ? calledArgs : List.of();
			movedFrom = projector.where();
			long number = queues.begin();
			state(MOVING);
			String unloaded = beyond != null ? beyond : projector.unloadedFace(forward, right, up);
			if (unloaded != null) {
				blocked(null, unloaded); // (past its reach, or what it holds isn't loaded: no one block to name, the user's)
			}
			return Result.ok(number);
		}
		return started;
	}

	@Method(doc = "release(): lets what it holds go (it falls from where it is). A command: after a move under way (to let go at once, stop first); true")
	public Result release(Arguments args) {
		if (projector != null && !state.equals(IDLE)) {
			projector.release();
		}
		state(IDLE);
		return Result.ok();
	}

	@Method(doc = "stop(): ends a move under way at once, where it is (its result: the move's, not ok, stopped), holding on to what it holds; never waits: true")
	public Result stop(Arguments args) {
		if (state.equals(MOVING)) {
			if (projector != null) {
				projector.stop();
			}
			state(HOLDING);
			queues.stopped(moving, call());
		}
		return Result.ok();
	}

	@Method(doc = "get(): {state, name, id, at}: what it's doing (idle, holding or moving), and what it holds: what it is, its own id, and where it is, {forward, right, up} in its computer's frame, as scan gives them; idle, it's {state} alone")
	public Result get(Arguments args) {
		Map<String, Object> now = new LinkedHashMap<>();
		now.put("state", state);
		if (projector != null && !state.equals(IDLE)) {
			Map<String, Object> held = projector.where();
			if (held == null) {
				held = projector.lastKnown(); // (gone since its last tick, which says so: as it last was, every field there)
			}
			if (held != null) {
				now.putAll(held);
			}
		}
		return Result.ok(now);
	}

	/** Its field got where it was moving. */
	public void arrived() {
		if (state.equals(MOVING)) {
			state(HOLDING);
			queues.ended(moving, null);
		}
	}

	/** Its field's move was stopped by a block ({@code block}: its id, null when none can be named; {@code face}: the face of what it holds that met it, in its computer's frame). */
	public void blocked(String block, String face) {
		if (state.equals(MOVING)) {
			state(HOLDING);
			queues.blocked(moving, block, face, call());
		}
	}

	/** It lost what it held ({@code why}): it holds nothing now. */
	public void lost(String why) {
		if (state.equals(IDLE)) {
			return;
		}
		boolean wasMoving = state.equals(MOVING);
		Map<String, Object> last = projector != null ? projector.lastKnown() : null; // (before it lets go: what it held, and where)
		Map<String, Object> call = wasMoving ? call() : null;
		String face = BLOCKED.equals(why) && projector != null ? projector.outOfReach() : null; // (before it lets go: the side of it past its reach)
		if (projector != null) {
			projector.release();
		}
		state(IDLE);
		if (LOST.equals(why)) {
			// What it held is gone (the user's: lost): what it was, its id, where it last was.
			String name = last == null ? "" : String.valueOf(last.get("name"));
			String id = last == null ? "" : String.valueOf(last.get("id"));
			@SuppressWarnings("unchecked")
			Map<String, Object> at = last == null ? Map.of("forward", 0L, "right", 0L, "up", 0L) : (Map<String, Object>) last.get("at");
			if (wasMoving) {
				queues.lost(moving, name, id, at, call); // (the move it was making ends with it)
			}
			queues.lostNotice(name, id, at);
			return;
		}
		if (BLOCKED.equals(why)) {
			// Out of its reach (the user's: blocked): no block to name, the side of what it held past the edge.
			if (wasMoving) {
				queues.blocked(moving, null, face, call); // (the move it was making ends with it)
			}
			queues.blockedNotice(null, face);
			return;
		}
		// Its power gone (the user's: a system failure, power missing).
		if (wasMoving) {
			queues.fault(moving, com.payonel.modularcomputers.runtime.Failure.missing(MISSING_POWER), call); // (the move it was making ends with it)
		}
		queues.faultNotice(com.payonel.modularcomputers.runtime.Failure.missing(MISSING_POWER));
	}

	/** The last command the board gave it and its arguments (the board's {@link #called}); the move under way's, and where what it holds was as it began. */
	private String calledMethod;
	/** The move under way's method: what its result is named after. */
	private String moving = MOVE;
	private List<Object> calledArgs = List.of();
	private List<Object> moveArgs = List.of();
	private Map<String, Object> movedFrom;

	@Override
	public void called(String method, List<Object> args) {
		calledMethod = method;
		calledArgs = DeviceQueues.given(args);
	}

	/** The move under way's call: its arguments as given, and how far it got in their terms, {forward, right, up} in its computer's frame: what it moved, or (moveTo's) where it is. */
	private Map<String, Object> call() {
		Object progress = List.of(0L, 0L, 0L);
		Map<String, Object> now = projector == null ? null : projector.where();
		if (now != null && moving.equals(MOVE_TO)) {
			Map<?, ?> at = (Map<?, ?>) now.get("at");
			progress = List.of(tidy(at.get("forward")), tidy(at.get("right")), tidy(at.get("up")));
		} else if (movedFrom != null && now != null) {
			progress = List.of(moved(now, "forward"), moved(now, "right"), moved(now, "up"));
		}
		return DeviceQueues.call(moveArgs, progress);
	}

	private Object moved(Map<String, Object> now, String axis) {
		double by = ((Number) ((Map<?, ?>) now.get("at")).get(axis)).doubleValue() - ((Number) ((Map<?, ?>) movedFrom.get("at")).get(axis)).doubleValue();
		return tidy(by);
	}

	/** A distance to a tenth, as its positions are; whole, an integer. */
	private static Object tidy(Object blocks) {
		double kept = Math.rint(((Number) blocks).doubleValue() * 10) / 10;
		return kept == Math.rint(kept) ? (Object) (long) kept : kept;
	}

	/** What it's doing now. */
	public String state() {
		return state;
	}

	private void state(String now) {
		if (!state.equals(now)) {
			state = now;
			changed();
		}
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

	/** No program runs on its computer: it lets go, and its events go. */
	@Override
	protected void dropData() {
		queues.clear();
		if (projector != null && !state.equals(IDLE)) {
			projector.release();
		}
		state(IDLE);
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

	/** Its events waiting, and its hold (its record's id: the hold itself is the world's, {@code FieldHolds}) and a move under way: they go on after a load (the user's). */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		saved.put("state", state);
		if (hold != null) {
			saved.put("hold", hold.toString());
		}
		if (state.equals(MOVING)) {
			saved.put("moving", moving);
			saved.put("args", new java.util.ArrayList<>(moveArgs));
		}
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
		state = saved.get("state") instanceof String was ? was : IDLE;
		hold = saved.get("hold") instanceof String id ? java.util.UUID.fromString(id) : null;
		moving = saved.get("moving") instanceof String method ? method : MOVE;
		moveArgs = saved.get("args") instanceof List<?> args ? List.copyOf(new java.util.ArrayList<Object>(args)) : List.of();
		if (hold == null) {
			state = IDLE;
		}
	}

	/** Its hold: its record's id in the world's {@code FieldHolds} (null: it holds nothing). */
	private java.util.UUID hold;

	public java.util.UUID hold() {
		return hold;
	}

	public void hold(java.util.UUID hold) {
		this.hold = hold;
	}
}
