package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.bus.LastBus;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Result;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A piston card (the user's, 2027-01-02): a robotic piston's API ({@link Pushing}) in a robot, its arms the robot's own,
 * on its six faces. It needs robotics, as a crafting card does: in a case or a hub each move fails (a fault: robotics
 * missing). Each waits for its robot's moves to end, and for a field to let the robot go; off where its robot's last
 * command left it, one ends {@code drifted}. The robot is free while an arm moves, and its arms come in as it moves or turns.
 */
public final class PistonCard extends Card implements Pushing {
	private final PistonMoves moves = new PistonMoves(this::changed, this::isAccepting);
	/** The robotics of the robot it's in (null: none). */
	private Supplier<RoboticsDevice> robot = () -> null;

	public PistonCard(CardKind kind) {
		super(kind);
	}

	/** Whether it pulls what's in front of an arm as it comes in. */
	public static boolean sticky(CardKind kind) {
		return kind == CardKind.STICKY_PISTON;
	}

	/** The robot it's in ({@code robot} gives null in anything else), its arms, and what blocks one on a face. */
	public void robotIn(Supplier<RoboticsDevice> robot, RoboticPiston.Arms arms, Function<Face, String> blocker) {
		this.robot = robot;
		moves.arms = arms;
		moves.blocker = blocker;
		moves.flying = () -> robot.get() != null && robot.get().flying();
	}

	/** An arm of its, back by itself after a push, pulled {@code blocks} blocks. */
	public void pulled(int blocks) {
		moves.pulled(blocks);
	}

	@Override
	public Result give(Arguments args, RoboticPiston.Motion motion) {
		RoboticsDevice robotics = robot.get();
		if (robotics == null) {
			return Buffered.missing(MISSING_ROBOTICS);
		}
		return robotics.offSpot() ? moves.drifted(args, motion, robotics.drift()) : moves.move(args, motion);
	}

	/** Its robot's drift: a move refused or ended drifted is its robot's. */
	@Override
	public Map<String, Object> drift() {
		RoboticsDevice robotics = robot.get();
		return robotics != null ? robotics.drift() : Pushing.super.drift();
	}

	/** Busy while an arm moves, else what its robot says (busy, held): the robot is what works it. In a case, nothing: its moves fail. */
	@Override
	public String refusal(String method) {
		RoboticsDevice robotics = robot.get();
		return robotics == null ? null : moves.busy() ? BUSY : robotics.refusal(method);
	}

	@Override
	public Object blocker(String method) {
		return moves.busy() ? null : robot.get();
	}

	@Override
	public String waitsFor() {
		RoboticsDevice robotics = robot.get();
		return moves.busy() || robotics == null ? DeviceQueue.ACTIONS : robotics.waitsFor();
	}

	@Override
	public void called(String method, List<Object> args) {
		moves.called(method, args);
	}

	@Override
	public boolean busy() {
		return moves.busy();
	}

	/** Each server tick while it's powered: a move running counts down, and ends. */
	public void tick() {
		moves.tick();
	}

	@Override
	public BusPower power() {
		return moves.power;
	}

	@Override
	public List<DeviceQueue> queues() {
		return moves.queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return moves.line;
	}

	@Override
	protected void dropData() {
		moves.clear();
	}

	@Override
	public void suspend() {
		super.suspend();
		moves.queues.suspend();
	}

	@Override
	public boolean kept() {
		return moves.queues.kept();
	}

	@Override
	public LastBus lastBus() {
		return moves.queues.lastBus();
	}

	@Override
	public void powerOff() {
		dropData();
	}

	@Override
	public Map<String, Object> saved() {
		return moves.saved();
	}

	@Override
	public void restore(Map<String, Object> saved) {
		moves.restore(saved);
	}
}
