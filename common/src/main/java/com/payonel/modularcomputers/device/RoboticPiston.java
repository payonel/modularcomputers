package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.InterruptLine;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.List;

/**
 * A robotic piston on the bus (user design, 2026-10-13): it pushes on any of its six faces but the
 * one with its cable port, as a real piston pushes, by the side's name. {@code push} is a pulse: the
 * arm goes out and comes back on its own; {@code extend} leaves it out until {@code retract}. Every
 * move costs power, whether it moved anything or not; extending an arm that's out already is free.
 * <p>
 * It's buffered ({@link Buffered}): each move is a command, ending in its event once the arm has
 * moved ({@link #tick}, its block's): a push once the arm is back. A move that can't start (the
 * cable's side, nothing that moves, no arm out to retract) is refused at once. Every move of a
 * method ends in its event, an extend whose arm is out already too (at once): a program waiting for
 * one never has to know which it was.
 */
public final class RoboticPiston implements Device, Buffered {
	/** Where its front is: the face opposite its cable port (null until its block says). */
	private java.util.function.Supplier<Face> front = () -> null;

	public void frontFrom(java.util.function.Supplier<Face> front) {
		this.front = front;
	}

	/** A vanilla piston's move, in ticks: an extend's or a retract's time. */
	public static final int MOVE_TICKS = 2;
	/** A push's time: out, and back (its block's arm time). */
	public static final int PUSH_TICKS = com.payonel.modularcomputers.block.RoboticPistonBlock.ARM_TICKS + MOVE_TICKS;
	private final BusPower power = new BusPower(0);
	private final InterruptLine line = new InterruptLine();
	private boolean accepting;
	/** Its block, told when what it saves changes ({@link Device#onChange}). */
	private Runnable changed = () -> {
	};
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.ACTUATOR, line,
		() -> this.changed.run(), () -> this.accepting)
		.withActions("how each push, extend and retract went: {seq, event = its method, action = the number its call answered, ok, or why and its fields, and its call}");
	/** The move running: its method, and the ticks till it's done (0: none). */
	private String moving;
	private int left;

	/** How the arm on a side moves. */
	public enum Motion {
		/** Out and back on its own. */
		PUSH,
		/** Out, and it stays out. */
		EXTEND,
		/** Back in. */
		RETRACT
	}

	/** What a move came to. */
	public enum Moved {
		/** It moved. */
		DONE,
		/** Extend or push: the arm was out already; retract: it was in (nothing moved, nothing to pay: not a failure, as a lit lamp lit again). */
		ALREADY,
		/** It couldn't push: what's in front won't move. */
		CANNOT_PUSH,
		/** The side is its cable port's: no arm there, blocked by what's on it. */
		CABLE
	}

	/** Moves an arm in the world. */
	public interface Arms {
		Moved move(String face, Motion motion);
	}

	private Arms arms = (face, motion) -> motion == Motion.RETRACT ? Moved.ALREADY : Moved.CANNOT_PUSH;
	/** The block keeping a push on a side from moving (null: none to name), in the world (its block). */
	private java.util.function.UnaryOperator<String> blocker = face -> null;
	/** The block next to it on a side (its cable port's: what blocks a move there), in the world (its block). */
	private java.util.function.UnaryOperator<String> neighbor = face -> null;

	@Override
	public DeviceType type() {
		return DeviceType.ACTUATOR;
	}

	@Override
	public BusPower power() {
		return power;
	}

	/** The last command the board gave it and its arguments (the board's {@link #called}). */
	private String calledMethod;
	private java.util.List<Object> calledArgs = java.util.List.of();

	@Override
	public void called(String method, java.util.List<Object> args) {
		calledMethod = method;
		calledArgs = DeviceQueues.given(args);
	}

	/** A move's call that moved nothing: its arguments as given, progress 0. */
	private java.util.Map<String, Object> call(String method) {
		return DeviceQueues.call(method.equals(calledMethod) ? calledArgs : java.util.List.of(), 0L);
	}

	/** How its arms move, in the world (its block). */
	public void moveWith(Arms arms) {
		this.arms = arms;
	}

	/** What keeps a push on a side from moving, in the world (its block): a block's id, or null. */
	public void blockedBy(java.util.function.UnaryOperator<String> blocker, java.util.function.UnaryOperator<String> neighbor) {
		this.blocker = blocker;
		this.neighbor = neighbor;
	}

	@Method(doc = "push(face): pushes as a piston does on that face (north, south, east, west, up or down; or front, back, left, right: its front is opposite its cable), and the arm comes back on its own. An action: its number at once (its result: push, once the arm is back; at once when its arm is out already, ok: nothing to do; or not ok, blocked: name, the first block down its line that won't move, \"\" when no one block is to blame, and face, the side), or false and why it can't start (bad_argument: no such face); on its cable port's side its end is blocked at once, by its cable (air when it's linked by Bluetooth)")
	public Result push(Arguments args) {
		return move(args, Motion.PUSH);
	}

	@Method(doc = "extend(face): pushes on that face and leaves the arm out until retract(face). An action: its number at once (its result: extend, once it's out; at once when it's out already, ok and free; or not ok, blocked, as push's), or false and why it can't start (bad_argument: no such face); on its cable port's side, blocked, as push's")
	public Result extend(Arguments args) {
		return move(args, Motion.EXTEND);
	}

	@Method(doc = "retract(face): takes the arm on that face back in (a sticky piston pulls what's in front of it). An action: its number at once (its result: retract, once it's in; at once when no arm is out there, ok: nothing to do), or false and why it can't start (bad_argument: no such face); on its cable port's side, blocked, as push's")
	public Result retract(Arguments args) {
		return move(args, Motion.RETRACT);
	}

	private Result move(Arguments args, Motion motion) {
		String face;
		try {
			face = Face.named(args.checkString(0), front.get()).id();
		} catch (IllegalArgumentException e) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, args.checkString(0), "face"));
		}
		Moved moved = arms.move(face, motion);
		if (moved != Moved.ALREADY) {
			power.charge(com.payonel.modularcomputers.config.ModConfig.costs().pistonPush()); // (moved or not)
		}
		String method = motion.name().toLowerCase(java.util.Locale.ROOT);
		long number = queues.begin();
		return switch (moved) {
			case DONE -> {
				moving = method;
				left = motion == Motion.PUSH ? PUSH_TICKS : MOVE_TICKS;
				changed.run();
				yield Result.ok(number);
			}
			case ALREADY -> {
				queues.ended(method, null); // (out already, or in: done as it starts)
				yield Result.ok(number);
			}
			case CANNOT_PUSH -> {
				// (its end at once, as every command's: blocked, the block, its face the world's way)
				queues.blocked(method, blocker.apply(face), face, call(method)); // (nothing moved: progress 0)
				yield Result.ok(number);
			}
			case CABLE -> {
				// (its cable port's side: no arm there, blocked by what's on it, its cable, or air with Bluetooth)
				queues.blocked(method, neighbor.apply(face), face, call(method));
				yield Result.ok(number);
			}
		};
	}

	@Override
	public java.util.Set<String> free() {
		return java.util.Set.of();
	}

	@Override
	public java.util.Set<String> actions() {
		return java.util.Set.of("push", "extend", "retract");
	}

	@Override
	public String refusal(String method) {
		return busy() ? BUSY : null;
	}

	/** A move under way. */
	@Override
	public boolean busy() {
		return moving != null;
	}

	/** Its block's tick: a move running counts down, and ends. */
	public void tick() {
		if (moving != null && --left <= 0) {
			String method = moving;
			moving = null;
			queues.ended(method, null);
		}
	}

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	@Override
	public void accepting(boolean accepting) {
		this.accepting = accepting;
		if (!accepting) {
			queues.clear(); // (its program's gone: what it held for it goes)
			moving = null; // (the arm finishes its move in the world, but its end is no later program's result)
			left = 0;
		}
	}

	@Override
	public void onChange(Runnable changed) {
		this.changed = changed;
	}

	/** What it holds stays, its program's ({@link com.payonel.modularcomputers.bus.Device#suspend}). */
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

	/** Its events waiting and the move under way (a save isn't a power cut: it ends after the load, its program hearing). */
	@Override
	public java.util.Map<String, Object> saved() {
		java.util.Map<String, Object> saved = new java.util.LinkedHashMap<>();
		queues.save(saved);
		if (moving != null) {
			saved.put("moving", moving);
			saved.put("left", (long) left);
		}
		return saved;
	}

	@Override
	public void restore(java.util.Map<String, Object> saved) {
		queues.restore(saved);
		moving = saved.get("moving") instanceof String was ? was : null;
		left = saved.get("left") instanceof Long ticks ? (int) (long) ticks : 0;
	}
}
