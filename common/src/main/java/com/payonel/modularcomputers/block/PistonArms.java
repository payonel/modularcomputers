package com.payonel.modularcomputers.block;

import com.payonel.modularcomputers.device.RoboticPiston;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The arms of a piston, in the world, whatever they come out of: a {@link RoboticPistonBlock}'s block, or the space a
 * robot with a piston card stands in. A push's arm goes back on its own ({@link #tick}); an extended one stays out
 * until it's retracted.
 */
public final class PistonArms {
	/** An extended arm: out until retracted. */
	private static final long HELD = Long.MAX_VALUE;
	/** When each arm that's out goes back, by side (game time); {@link #HELD} for an extended one. */
	private final Map<Direction, Long> out = new EnumMap<>(Direction.class);
	private final Supplier<Level> level;
	private final Supplier<BlockPos> base;
	private final Runnable changed;
	private final IntConsumer pulled;

	/** Arms out of {@code base}; {@code changed}: what's out did; {@code pulled}: how many blocks an arm coming back by itself pulled, or tried to. */
	public PistonArms(Supplier<Level> level, Supplier<BlockPos> base, Runnable changed, IntConsumer pulled) {
		this.level = level;
		this.base = base;
		this.changed = changed;
		this.pulled = pulled;
	}

	/** Moves the arm on {@code side} now, or says why it doesn't; {@code sticky}: it's a sticky piston's. */
	public RoboticPiston.Moved move(Direction side, RoboticPiston.Motion motion, boolean sticky) {
		boolean already = out.containsKey(side) && armOut(side);
		if (motion == RoboticPiston.Motion.RETRACT) {
			if (!already) {
				return RoboticPiston.Moved.ALREADY;
			}
			out.remove(side);
			int pulled = RoboticPistonBlock.retract(level.get(), base.get(), side, true);
			changed.run();
			return RoboticPiston.Moved.done(pulled);
		}
		if (already) {
			if (motion == RoboticPiston.Motion.EXTEND) {
				out.put(side, HELD); // (out already: now it stays; a push has nothing to do)
				changed.run();
			}
			return RoboticPiston.Moved.ALREADY;
		}
		RoboticPiston.Moved pushed = RoboticPistonBlock.push(level.get(), base.get(), side, sticky);
		if (pushed.how() != RoboticPiston.How.DONE) {
			return pushed;
		}
		out.put(side, motion == RoboticPiston.Motion.EXTEND ? HELD : level.get().getGameTime() + RoboticPistonBlock.ARM_TICKS);
		changed.run();
		return pushed;
	}

	/** Server, every tick: arms whose push is over go back (an arm found out with no time, after a load, goes back too). */
	public void tick() {
		long now = level.get().getGameTime();
		for (Direction side : Direction.values()) {
			if (!out.containsKey(side) && armOut(side)) {
				out.put(side, now + RoboticPistonBlock.ARM_TICKS);
			}
		}
		out.entrySet().removeIf(arm -> {
			if (arm.getValue() == HELD) {
				return !armOut(arm.getKey()); // an extended arm stays, unless it's gone (broken; a command can take it alone)
			}
			if (now < arm.getValue()) {
				return false;
			}
			int blocks = RoboticPistonBlock.retract(level.get(), base.get(), arm.getKey(), true);
			if (blocks > 0) {
				pulled.accept(blocks);
			}
			return true;
		});
	}

	/** Whether any is out. */
	public boolean any() {
		return !out.isEmpty();
	}

	/** Every arm comes in at once, pulling nothing: what they come out of goes. */
	public void in() {
		for (Direction side : out.keySet()) {
			RoboticPistonBlock.retract(level.get(), base.get(), side, false);
		}
		out.clear();
		changed.run();
	}

	/** Its arm is out on {@code side} (an arm there facing away from it), or sliding out. */
	private boolean armOut(Direction side) {
		BlockPos at = base.get().relative(side);
		return isArm(level.get().getBlockState(at), side) || sliding(level.get(), base.get(), side);
	}

	/** Whether an arm is sliding out of {@code base} on {@code side}, on a server or a player's game. */
	public static boolean sliding(Level level, BlockPos base, Direction side) {
		BlockEntity there = level.getBlockEntity(base.relative(side));
		return there instanceof PistonMovingBlockEntity moving && moving.isExtending() && isArm(moving.getMovedState(), side);
	}

	private static boolean isArm(BlockState state, Direction side) {
		return state.is(ModBlocks.ROBOTIC_PISTON_ARM) && state.getValue(RoboticPistonArmBlock.FACING) == side;
	}

	/** The sides an extended arm is out on, by name: what's saved. */
	public List<String> extended() {
		return out.entrySet().stream().filter(arm -> arm.getValue() == HELD).map(arm -> arm.getKey().getName()).toList();
	}

	/** Those a save held out; a push's arm found out goes back by itself ({@link #tick}). */
	public void extended(List<String> sides) {
		out.clear();
		for (String name : sides) {
			Direction side = Direction.byName(name);
			if (side != null) {
				out.put(side, HELD);
			}
		}
	}
}
