package com.payonel.modularcomputers.entity;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

/**
 * The redstone a robot's redstone cards put out in the world (the user's, 2027-01-02: the card emits it, round
 * whatever holds it, so it goes where the robot goes). The game asks a place's block for its signal, and a robot is
 * an entity, so what a robot puts out is kept here by the space it's in, and {@code mixin.EntitySignals} adds
 * it to what the game finds there. Its neighbours are told as it changes, as a block's are. On the server's thread, as
 * redstone is.
 */
public final class GolemRedstone {
	/** Each world's robots putting redstone out, by the space each is in. */
	private static final Map<ServerLevel, Long2ObjectOpenHashMap<List<GolemRedstone>>> OUT = new WeakHashMap<>();
	private static final int[] NONE = new int[Direction.values().length];

	private final BotGolem golem;
	/** Where it puts out what it does now (null: it puts out nothing), and what, by the world's side. */
	private ServerLevel level;
	private BlockPos pos;
	private int[] signals = NONE;

	GolemRedstone(BotGolem golem) {
		this.golem = golem;
	}

	/** The signal robots at {@code pos} put out toward a neighbour, the strongest; {@code direction} is from the neighbour to there, as a block's {@code getSignal}. */
	public static int at(Object world, BlockPos pos, Direction direction) {
		if (!(world instanceof ServerLevel level) || OUT.isEmpty()) {
			return 0; // (a player's game asks too, on its own thread: what's here is the server's)
		}
		var places = OUT.get(level);
		List<GolemRedstone> there = places == null ? null : places.get(pos.asLong());
		int strongest = 0;
		if (there != null) {
			for (GolemRedstone each : there) {
				strongest = Math.max(strongest, each.signals[direction.getOpposite().ordinal()]);
			}
		}
		return strongest;
	}

	/**
	 * The signal robots standing in {@code pos} put down on the block in their own space (dust, a rail): what
	 * they put out below them, as that block is under them too (the user's, 2027-01-02).
	 */
	public static int onto(Object world, BlockPos pos) {
		if (!(world instanceof ServerLevel level) || OUT.isEmpty()) {
			return 0;
		}
		var places = OUT.get(level);
		List<GolemRedstone> there = places == null ? null : places.get(pos.asLong());
		int strongest = 0;
		if (there != null) {
			for (GolemRedstone each : there) {
				strongest = Math.max(strongest, each.signals[Direction.DOWN.ordinal()]);
			}
		}
		return strongest;
	}

	/** Looks at where it is and what its cards put out on each side: changed, its neighbours, there and where it was, look again. */
	void update() {
		if (!(golem.level() instanceof ServerLevel now)) {
			return;
		}
		int[] next = new int[NONE.length];
		for (Direction side : Direction.values()) {
			next[side.ordinal()] = golem.board().redstoneOut(side.getOpposite());
		}
		BlockPos here = golem.blockPosition();
		if (Arrays.equals(next, signals) && (pos == null || level == now && pos.equals(here))) {
			return;
		}
		put(now, here, next, true);
	}

	/** It's gone from its world: its signal too, its neighbours told unless its chunk only unloads. */
	void gone(boolean tell) {
		put(null, null, NONE, tell);
	}

	private void put(ServerLevel now, BlockPos here, int[] next, boolean tell) {
		ServerLevel wasIn = level;
		BlockPos was = pos;
		if (was != null) {
			var places = OUT.get(wasIn);
			List<GolemRedstone> there = places.get(was.asLong());
			there.remove(this);
			if (there.isEmpty()) {
				places.remove(was.asLong());
			}
			if (places.isEmpty()) {
				OUT.remove(wasIn);
			}
		}
		boolean any = !Arrays.equals(next, NONE);
		level = any ? now : null;
		pos = any ? here : null;
		signals = any ? next : NONE;
		if (any) {
			OUT.computeIfAbsent(now, each -> new Long2ObjectOpenHashMap<>()).computeIfAbsent(here.asLong(), each -> new ArrayList<>()).add(this);
		}
		if (!tell) {
			return;
		}
		if (was != null && !(any && wasIn == now && was.equals(here))) {
			tell(wasIn, was);
		}
		if (any) {
			tell(now, here);
		}
	}

	/** What's round a place, and the block in it, look again. */
	private static void tell(ServerLevel level, BlockPos pos) {
		level.updateNeighborsAt(pos, level.getBlockState(pos).getBlock());
		level.neighborChanged(pos, level.getBlockState(pos).getBlock(), null);
	}
}
