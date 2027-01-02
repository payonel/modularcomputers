package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.config.ModConfig;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Failure;
import com.payonel.modularcomputers.runtime.Result;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * A piston's moves, whichever device gives them (a {@link RoboticPiston}, a {@link PistonCard}: {@link Pushing}):
 * one at a time, its power, its results, and what it saves. {@link RoboticPiston.Arms} move in the world.
 */
final class PistonMoves {
	final BusPower power = new BusPower(0);
	final InterruptLine line = new InterruptLine();
	final DeviceQueues queues;
	/** Its device's holder, told when what it saves changes. */
	private final Runnable changed;
	/** The move running: its method, and the ticks till it's done (null: none). */
	private String moving;
	private int left;
	/** The last command the board gave it and its arguments (the board's {@link Buffered#called}). */
	private String calledMethod;
	private List<Object> calledArgs = List.of();

	RoboticPiston.Arms arms = (face, motion) -> motion == RoboticPiston.Motion.RETRACT ? RoboticPiston.Moved.ALREADY : RoboticPiston.Moved.CANNOT_PUSH;
	/** The block keeping a push on a side from moving (null: none to name), in the world. */
	Function<Face, String> blocker = face -> null;
	/** Whether its holder is in the air, with no ground to push from. */
	BooleanSupplier flying = () -> false;
	/** The block next to it on a side (a block's cable port's: what blocks a move there), in the world. */
	Function<Face, String> neighbor = face -> null;

	PistonMoves(Runnable changed, BooleanSupplier accepting) {
		this.changed = changed;
		queues = new DeviceQueues(DeviceType.ACTUATOR, line, changed, accepting)
			.withActions("how each push, extend and retract went: {seq, event = its method, action = the number its call answered, ok, or why and its fields, and its call}");
	}

	void called(String method, List<Object> args) {
		calledMethod = method;
		calledArgs = DeviceQueues.given(args);
	}

	/** A move's call that moved nothing: its arguments as given, progress 0. */
	private Map<String, Object> call(String method) {
		return DeviceQueues.call(method.equals(calledMethod) ? calledArgs : List.of(), 0L);
	}

	/** The face a move's first argument names, or null: no such face ({@link #noSuchFace}). */
	private static Face face(Arguments args) {
		try {
			return Face.named(args.checkString(0));
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static Result noSuchFace(Arguments args) {
		return Result.fail(Failure.badArgument(1, args.checkString(0), "face"));
	}

	private static String method(RoboticPiston.Motion motion) {
		return motion.name().toLowerCase(Locale.ROOT);
	}

	/** A push's arm came back by itself, pulling {@code blocks} blocks (a sticky one's): paid as pushing them is (the user's, 2027-01-02). */
	void pulled(int blocks) {
		power.charge(cost(blocks));
	}

	/**
	 * What a move costs: a push's cost for each block it moves, or tried to (the user's, 2027-01-02: a push that fails
	 * was made all the same), one for its arm alone; more in the air.
	 */
	private int cost(int blocks) {
		return (int) Math.ceil(ModConfig.costs().pistonPush() * Math.max(1, blocks) * (flying.getAsBoolean() ? ModConfig.costs().pistonFlying() : 1));
	}

	/** Starts a move, its number, or why it can't be given; one that moves nothing ends at once. */
	Result move(Arguments args, RoboticPiston.Motion motion) {
		Face face = face(args);
		if (face == null) {
			return noSuchFace(args);
		}
		RoboticPiston.Moved moved = arms.move(face, motion);
		if (moved.how() != RoboticPiston.How.ALREADY) {
			power.charge(cost(moved.blocks()));
		}
		String method = method(motion);
		long number = queues.begin();
		switch (moved.how()) {
			case DONE -> {
				moving = method;
				left = motion == RoboticPiston.Motion.PUSH ? RoboticPiston.PUSH_TICKS : RoboticPiston.MOVE_TICKS;
				changed.run();
			}
			case ALREADY -> queues.ended(method, null); // (out already, or in: done as it starts)
			// (its end at once, as every command's: blocked, the block, and the face; nothing moved: progress 0)
			case CANNOT_PUSH -> queues.blocked(method, blocker.apply(face), face.id(), call(method));
			// (its cable port's side: no arm there, blocked by what's on it, its cable, or air with Bluetooth)
			case CABLE -> queues.blocked(method, neighbor.apply(face), face.id(), call(method));
		}
		return Result.ok(number);
	}

	/** A move whose holder is off where its last command left it: it ends as it starts, drifted (the user's: positional, always). */
	Result drifted(Arguments args, RoboticPiston.Motion motion, Map<String, Object> drift) {
		if (face(args) == null) {
			return noSuchFace(args);
		}
		long number = queues.begin();
		String method = method(motion);
		queues.drifted(method, drift, call(method));
		return Result.ok(number);
	}

	/** A move under way. */
	boolean busy() {
		return moving != null;
	}

	/** Its holder's tick: a move running counts down, and ends. */
	void tick() {
		if (moving != null && --left <= 0) {
			String method = moving;
			moving = null;
			queues.ended(method, null);
		}
	}

	/** Its program's gone: what it held for it goes, and the move under way is no later program's (the arm finishes it in the world). */
	void clear() {
		queues.clear();
		moving = null;
		left = 0;
	}

	/** Its results waiting and the move under way (a save isn't a power cut: it ends after the load, its program hearing). */
	Map<String, Object> saved() {
		Map<String, Object> saved = new java.util.LinkedHashMap<>();
		queues.save(saved);
		if (moving != null) {
			saved.put("moving", moving);
			saved.put("left", (long) left);
		}
		return saved;
	}

	void restore(Map<String, Object> saved) {
		queues.restore(saved);
		moving = saved.get("moving") instanceof String was ? was : null;
		left = saved.get("left") instanceof Long ticks ? (int) (long) ticks : 0;
	}
}
