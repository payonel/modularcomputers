package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Result;

/**
 * A robotic piston on the bus (user design, 2026-10-13): it pushes on any of its six faces but the
 * one with its cable port, as a real piston pushes; its front faces the player who placed it. Its
 * methods are {@link Pushing}'s, its moves {@link PistonMoves}'. Every move costs power, whether it moved
 * anything or not; extending an arm that's out already is free.
 * <p>
 * It's buffered ({@link Buffered}): each move is a command, ending in its event once the arm has
 * moved ({@link #tick}, its block's): a push once the arm is back. A move that can't start (the
 * cable's side, nothing that moves, no arm out to retract) is refused at once. Every move of a
 * method ends in its event, an extend whose arm is out already too (at once): a program waiting for
 * one never has to know which it was.
 */
public final class RoboticPiston implements Device, Pushing {
	/** A vanilla piston's move, in ticks: an extend's or a retract's time. */
	public static final int MOVE_TICKS = 2;
	/** A push's time: out, and back (its arm's time out). */
	public static final int PUSH_TICKS = com.payonel.modularcomputers.block.RoboticPistonBlock.ARM_TICKS + MOVE_TICKS;
	private boolean accepting;
	/** Its block, told when what it saves changes ({@link Device#onChange}). */
	private Runnable changed = () -> {
	};
	private final PistonMoves moves = new PistonMoves(() -> this.changed.run(), () -> this.accepting);

	/** How the arm on a side moves. */
	public enum Motion {
		/** Out and back on its own. */
		PUSH,
		/** Out, and it stays out. */
		EXTEND,
		/** Back in. */
		RETRACT
	}

	/** How a move began: what it came to, and how many blocks it moved, or tried to. */
	public record Moved(How how, int blocks) {
		/** It moved, its arm alone. */
		public static final Moved DONE = done(0);
		public static final Moved ALREADY = new Moved(How.ALREADY, 0);
		/** It couldn't push, and what wouldn't move was right in front of it. */
		public static final Moved CANNOT_PUSH = cannotPush(0);
		public static final Moved CABLE = new Moved(How.CABLE, 0);

		/** It moved, with {@code blocks} blocks. */
		public static Moved done(int blocks) {
			return new Moved(How.DONE, blocks);
		}

		/** It couldn't move the {@code blocks} blocks it pushed on. */
		public static Moved cannotPush(int blocks) {
			return new Moved(How.CANNOT_PUSH, blocks);
		}
	}

	/** What a move came to, as it began. */
	public enum How {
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
		Moved move(Face face, Motion motion);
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
		return DeviceType.ACTUATOR;
	}

	@Override
	public BusPower power() {
		return moves.power;
	}

	@Override
	public void called(String method, java.util.List<Object> args) {
		moves.called(method, args);
	}

	/** How its arms move, in the world (its block). */
	public void moveWith(Arms arms) {
		moves.arms = arms;
	}

	/** What keeps a push on a side from moving, in the world (its block): a block's id, or null. */
	public void blockedBy(java.util.function.Function<Face, String> blocker, java.util.function.Function<Face, String> neighbor) {
		moves.blocker = blocker;
		moves.neighbor = neighbor;
	}

	/** An arm of its, back by itself after a push, pulled {@code blocks} blocks. */
	public void pulled(int blocks) {
		moves.pulled(blocks);
	}

	@Override
	public Result give(Arguments args, Motion motion) {
		return moves.move(args, motion);
	}

	@Override
	public String refusal(String method) {
		return busy() ? BUSY : null;
	}

	/** A move under way. */
	@Override
	public boolean busy() {
		return moves.busy();
	}

	/** Its block's tick: a move running counts down, and ends. */
	public void tick() {
		moves.tick();
	}

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return moves.queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return moves.line;
	}

	@Override
	public void accepting(boolean accepting) {
		this.accepting = accepting;
		if (!accepting) {
			moves.clear();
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
		moves.queues.suspend();
	}

	@Override
	public boolean kept() {
		return moves.queues.kept();
	}

	@Override
	public com.payonel.modularcomputers.bus.LastBus lastBus() {
		return moves.queues.lastBus();
	}

	@Override
	public java.util.Map<String, Object> saved() {
		return moves.saved();
	}

	@Override
	public void restore(java.util.Map<String, Object> saved) {
		moves.restore(saved);
	}
}
