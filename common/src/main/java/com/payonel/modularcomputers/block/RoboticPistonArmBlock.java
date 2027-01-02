package com.payonel.modularcomputers.block;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DirectionalBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A robotic piston's arm, out while it pushes ({@link RoboticPistonBlock#push}): a piston head,
 * shaped as vanilla's, facing the way it pushed, sticky on a sticky piston. It can't be pushed. It and
 * its piston are one thing, as vanilla's head and base are (the user's, 2026-12-31): broken, whatever
 * broke it, its piston breaks too and drops; with its piston gone, it goes. Only its piston takes it
 * back alone ({@link RoboticPistonBlock#retract}: a move by a piston, which breaks nothing). A robot's
 * (a piston card's) is out of the space the robot stands in: broken, the robot's as it was, without it.
 */
public final class RoboticPistonArmBlock extends DirectionalBlock {
	public static final BooleanProperty STICKY = BooleanProperty.create("sticky");

	public RoboticPistonArmBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(STICKY, false));
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(FACING, STICKY);
	}

	/** Vanilla's head, facing the same way: the same shape. */
	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return Blocks.PISTON_HEAD.defaultBlockState().setValue(PistonHeadBlock.FACING, state.getValue(FACING))
			.setValue(BlockStateProperties.SHORT, false).getShape(level, pos, context);
	}

	/** Where its piston is. */
	private static BlockPos base(BlockState arm, BlockPos pos) {
		return pos.relative(arm.getValue(FACING).getOpposite());
	}

	/** Whether {@code base} is a piston this arm can be of: of its kind, its cable port on another side. */
	private static boolean fits(BlockState arm, BlockState base) {
		return base.getBlock() instanceof RoboticPistonBlock piston && piston.sticky() == arm.getValue(STICKY)
			&& base.getValue(RoboticPistonBlock.PORT) != arm.getValue(FACING);
	}

	/** Broken by a player whose blocks drop nothing (creative), its piston drops nothing either. */
	@Override
	public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
		if (!level.isClientSide() && player.preventsBlockDrops() && fits(state, level.getBlockState(base(state, pos)))) {
			level.destroyBlock(base(state, pos), false);
		}
		return super.playerWillDestroy(level, pos, state, player);
	}

	@Override
	protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
		if (!movedByPiston && fits(state, level.getBlockState(base(state, pos)))) {
			level.destroyBlock(base(state, pos), true);
		}
	}

	@Override
	protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
		return fits(state, level.getBlockState(base(state, pos))) || level instanceof Level world && robotIn(world, base(state, pos));
	}

	/** Whether a robot stands in {@code base}, or may: its chunk's entities aren't loaded yet. */
	private static boolean robotIn(Level level, BlockPos base) {
		if (level instanceof ServerLevel server && !server.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.containing(base).pack())) {
			return true;
		}
		return !level.getEntitiesOfClass(com.payonel.modularcomputers.entity.BotGolem.class, new net.minecraft.world.phys.AABB(base),
			golem -> golem.isAlive() && golem.blockPosition().equals(base)).isEmpty();
	}

	@Override
	protected BlockState updateShape(BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos, Direction toward, BlockPos neighborPos,
		BlockState neighbor, RandomSource random) {
		return toward.getOpposite() == state.getValue(FACING) && !state.canSurvive(level, pos) ? Blocks.AIR.defaultBlockState()
			: super.updateShape(state, level, ticks, pos, toward, neighborPos, neighbor, random);
	}
}
