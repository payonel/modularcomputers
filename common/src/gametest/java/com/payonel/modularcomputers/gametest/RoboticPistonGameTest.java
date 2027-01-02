package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.block.ModBlocks;
import com.payonel.modularcomputers.block.RoboticPistonBlock;
import com.payonel.modularcomputers.block.RoboticPistonBlockEntity;
import com.payonel.modularcomputers.device.RoboticPiston;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Result;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/** The robotic piston pushes on any face but its cable's, as a real piston does (user design, 2026-10-13). */
public class RoboticPistonGameTest {
	private static final BlockPos PISTON = new BlockPos(2, 2, 2);

	private static RoboticPistonBlockEntity piston(GameTestHelper helper, Block block) {
		helper.setBlock(PISTON, block.defaultBlockState().setValue(RoboticPistonBlock.PORT, Direction.DOWN)); // its cable below, its front north
		return helper.getBlockEntity(PISTON, RoboticPistonBlockEntity.class);
	}

	private static Result push(RoboticPistonBlockEntity piston, String side) {
		return piston.device().push(new Arguments(List.of(side)));
	}

	/** Its events from now on (as a running program's would be: it takes data). */
	private static List<Object> ends(RoboticPistonBlockEntity piston) {
		piston.device().accepting(true);
		return new java.util.ArrayList<>();
	}

	/** Its next end, taken (null: none yet). */
	private static Object next(RoboticPistonBlockEntity piston) {
		return GameTests.withoutCall(Queued.next(piston.device()));
	}

	/** A blocked end (the user's: one shape): the block that won't move (null: none to name), its face. */
	private static Map<String, Object> blocked(String method, String block, String face) {
		return Map.of("event", method, "ok", false, "why", "blocked", "name", block == null ? "" : block, "face", face);
	}

	@GameTest(maxTicks = 60)
	public void itPushesABlockAndItsArmComesOutAndGoesBack(GameTestHelper helper) {
		RoboticPistonBlockEntity piston = piston(helper, ModBlocks.ROBOTIC_PISTON);
		helper.setBlock(PISTON.east(), Blocks.STONE);
		Result pushed = push(piston, "right");
		helper.assertTrue(Queued.started(pushed), "a push: true");
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertBlockPresent(Blocks.STONE, PISTON.east(2));
				helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, PISTON.east());
			})
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.AIR, PISTON.east())) // the arm goes back
			.thenExecute(() -> helper.assertBlockPresent(Blocks.STONE, PISTON.east(2))) // what it pushed stays
			.thenSucceed();
	}

	/** A push's price: the block it pushed, and for a sticky piston the one its arm brings back (the user's, 2027-01-02). */
	@GameTest(maxTicks = 100)
	public void aStickyPushPaysForTheWayBackToo(GameTestHelper helper) {
		long push = com.payonel.modularcomputers.config.ModConfig.costs().pistonPush();
		paysFor(helper, piston(helper, ModBlocks.ROBOTIC_STICKY_PISTON), PISTON.east(), 2 * push);
	}

	@GameTest(maxTicks = 100)
	public void aPlainPushPaysForThePushAlone(GameTestHelper helper) {
		long push = com.payonel.modularcomputers.config.ModConfig.costs().pistonPush();
		paysFor(helper, piston(helper, ModBlocks.ROBOTIC_PISTON), PISTON.east(2), push);
	}

	/** Pushes a stone on its right, which ends up {@code there}, and has cost {@code price} by then. */
	private void paysFor(GameTestHelper helper, RoboticPistonBlockEntity piston, BlockPos there, long price) {
		helper.setBlock(PISTON.east(), Blocks.STONE);
		piston.device().power().supply(this);
		push(piston, "right");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.STONE, PISTON.east(2)))
			.thenIdle(RoboticPistonBlock.ARM_TICKS * 3)
			.thenExecute(() -> {
				helper.assertBlockPresent(Blocks.STONE, there);
				helper.assertValueEqual(piston.device().power().collect(0), price, "its price");
			})
			.thenSucceed();
	}

	@GameTest
	public void theCablesSideAndWhatWontMoveCantBePushed(GameTestHelper helper) {
		RoboticPistonBlockEntity piston = piston(helper, ModBlocks.ROBOTIC_PISTON);
		ends(piston);
		helper.setBlock(PISTON.west(), Blocks.OBSIDIAN);
		helper.assertTrue(Queued.started(push(piston, "down")), "the cable's side: a command too");
		Object cable = next(piston);
		helper.assertTrue(java.util.Objects.equals(cable, blocked("push", "minecraft:air", "down")), "blocked by what's on it (no cable here): " + cable);
		helper.assertTrue(Queued.started(push(piston, "left")), "a command: true, its end says how");
		helper.assertTrue(java.util.Objects.equals(next(piston), blocked("push", "minecraft:obsidian", "left")), "blocked by the obsidian, on its left (west)");
		helper.assertBlockPresent(Blocks.OBSIDIAN, PISTON.west());
		helper.assertTrue(push(piston, "sideways").failed(), "no such side");
		helper.succeed();
	}

	/** What won't move needn't be next to it (the user's): the first down its line, as the game's own rules have it. */
	@GameTest
	public void obsidianDownTheLineIsTheBlockThatBlocksIt(GameTestHelper helper) {
		RoboticPistonBlockEntity piston = piston(helper, ModBlocks.ROBOTIC_PISTON);
		ends(piston);
		helper.setBlock(PISTON.east(), Blocks.STONE);
		helper.setBlock(PISTON.east(2), Blocks.DIRT);
		helper.setBlock(PISTON.east(3), Blocks.OBSIDIAN);
		piston.device().extend(new Arguments(List.of("right")));
		Object end = next(piston);
		helper.assertTrue(java.util.Objects.equals(end, blocked("extend", "minecraft:obsidian", "right")), "the obsidian three along: " + end);
		helper.assertBlockPresent(Blocks.STONE, PISTON.east());
		helper.succeed();
	}

	/** More than a piston moves: no one block is to blame, so none is named (the user's). */
	@GameTest
	public void moreThanAPistonMovesNamesNoBlock(GameTestHelper helper) {
		RoboticPistonBlockEntity piston = piston(helper, ModBlocks.ROBOTIC_PISTON);
		ends(piston);
		for (int i = 1; i <= net.minecraft.world.level.block.piston.PistonStructureResolver.MAX_PUSH_DEPTH + 1; i++) {
			helper.setBlock(PISTON.above(i), Blocks.STONE);
		}
		push(piston, "up");
		Object end = next(piston);
		helper.assertTrue(java.util.Objects.equals(end, blocked("push", null, "up")), "blocked, no block named: " + end);
		helper.succeed();
	}

	private static Result move(RoboticPistonBlockEntity piston, String method, String side) {
		Arguments args = new Arguments(List.of(side));
		return method.equals("extend") ? piston.device().extend(args) : piston.device().retract(args);
	}

	@GameTest(maxTicks = 80)
	public void anExtendedArmStaysOutUntilRetracted(GameTestHelper helper) {
		RoboticPistonBlockEntity piston = piston(helper, ModBlocks.ROBOTIC_STICKY_PISTON);
		helper.setBlock(PISTON.north(), Blocks.STONE);
		ends(piston);
		helper.assertTrue(Queued.started(move(piston, "retract", "front")), "nothing out to retract: nothing to do, true (the user's: a lit lamp lit again)");
		helper.assertTrue(java.util.Objects.equals(next(piston), Map.of("event", "retract", "ok", true)), "and its end, ok");
		helper.assertTrue(!move(piston, "extend", "front").failed(), "extend");
		helper.assertTrue(!move(piston, "extend", "front").failed(), "extend again: it's out, true");
		helper.assertTrue(Queued.started(push(piston, "front")), "a push with its arm out: it's out, true");
		var registries = helper.getLevel().registryAccess();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, PISTON.north()))
			.thenIdle(RoboticPistonBlock.ARM_TICKS * 3)
			.thenExecute(() -> {
				helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, PISTON.north()); // still out
				helper.assertBlockPresent(Blocks.STONE, PISTON.north(2));
				// It stays out through a save and a load.
				RoboticPistonBlockEntity loaded = (RoboticPistonBlockEntity) net.minecraft.world.level.block.entity.BlockEntity.loadStatic(
					piston.getBlockPos(), piston.getBlockState(), piston.saveWithFullMetadata(registries), registries);
				helper.getLevel().setBlockEntity(loaded);
			})
			.thenIdle(RoboticPistonBlock.ARM_TICKS * 2)
			.thenExecute(() -> {
				helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, PISTON.north());
				RoboticPistonBlockEntity loaded = helper.getBlockEntity(PISTON, RoboticPistonBlockEntity.class);
				helper.assertTrue(!move(loaded, "retract", "front").failed(), "retract");
			})
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.STONE, PISTON.north())) // a sticky one pulls it back
			.thenExecute(() -> helper.assertBlockPresent(Blocks.AIR, PISTON.north(2)))
			.thenSucceed();
	}

	@GameTest(maxTicks = 60)
	public void aStickyOnePullsBackWhatItPushed(GameTestHelper helper) {
		RoboticPistonBlockEntity piston = piston(helper, ModBlocks.ROBOTIC_STICKY_PISTON);
		helper.setBlock(PISTON.above(), Blocks.STONE);
		helper.assertTrue(!push(piston, "up").failed(), "a push");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.STONE, PISTON.above(2)))
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.STONE, PISTON.above())) // pulled back
			.thenSucceed();
	}

	/** The pistons dropped near it. */
	private static List<net.minecraft.world.entity.item.ItemEntity> dropped(GameTestHelper helper) {
		return helper.getEntities(net.minecraft.world.entity.EntityTypes.ITEM, PISTON, 4);
	}

	/** A piston with two arms held out, then {@code broken}, and what's left once it has been. */
	private static void withTwoArmsOut(GameTestHelper helper, Runnable broken, int drops) {
		RoboticPistonBlockEntity piston = piston(helper, ModBlocks.ROBOTIC_PISTON);
		piston.device().extend(new Arguments(List.of("front")));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, PISTON.north()))
			.thenExecute(() -> piston.device().extend(new Arguments(List.of("right"))))
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, PISTON.east()))
			.thenExecute(broken)
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertBlockPresent(Blocks.AIR, PISTON);
				helper.assertBlockPresent(Blocks.AIR, PISTON.north());
				helper.assertBlockPresent(Blocks.AIR, PISTON.east());
				var items = dropped(helper);
				helper.assertTrue(items.size() == drops, "dropped " + items);
				helper.assertTrue(items.stream().allMatch(item -> item.getItem().is(ModBlocks.ROBOTIC_PISTON.asItem()) && item.getItem().getCount() == 1), "the piston: " + items);
			})
			.thenSucceed();
	}

	/** As the game's own piston (the user's, 2026-12-31): its arm broken, the piston breaks and drops, its other arms gone with it. */
	@GameTest(maxTicks = 60)
	public void anArmBrokenBreaksItsPiston(GameTestHelper helper) {
		var player = GameTests.serverPlayer(helper);
		player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
		withTwoArmsOut(helper, () -> helper.assertTrue(player.gameMode.destroyBlock(helper.absolutePos(PISTON.north())), "broken"), 1);
	}

	/** In creative nothing drops, as from any block. */
	@GameTest(maxTicks = 60)
	public void anArmBrokenInCreativeDropsNothing(GameTestHelper helper) {
		var player = GameTests.serverPlayer(helper);
		player.setGameMode(net.minecraft.world.level.GameType.CREATIVE);
		withTwoArmsOut(helper, () -> player.gameMode.destroyBlock(helper.absolutePos(PISTON.north())), 0);
	}

	/** The other way too: the piston broken, no arm is left standing. */
	@GameTest(maxTicks = 60)
	public void aPistonBrokenTakesItsArms(GameTestHelper helper) {
		withTwoArmsOut(helper, () -> helper.getLevel().destroyBlock(helper.absolutePos(PISTON), true), 1);
	}

	/** Broken while an arm is still sliding out, it leaves none either. */
	@GameTest(maxTicks = 60)
	public void aPistonBrokenAsItsArmSlidesOutLeavesNone(GameTestHelper helper) {
		RoboticPistonBlockEntity piston = piston(helper, ModBlocks.ROBOTIC_PISTON);
		piston.device().extend(new Arguments(List.of("front")));
		helper.assertBlockPresent(Blocks.MOVING_PISTON, PISTON.north());
		helper.getLevel().destroyBlock(helper.absolutePos(PISTON), true);
		helper.startSequence()
			.thenIdle(10)
			.thenExecute(() -> helper.assertBlockPresent(Blocks.AIR, PISTON.north()))
			.thenSucceed();
	}

	/** Its front faces the player who placed it, its port what it was placed on (the user's): every face has a name, standing on its cable too. */
	@GameTest(maxTicks = 40)
	public void placedOnACableItsFrontFacesThePlayerAndItsSidesAreItsOwn(GameTestHelper helper) {
		helper.setBlock(PISTON.below(), ModBlocks.CABLE);
		var player = GameTests.serverPlayer(helper);
		player.setGameMode(net.minecraft.world.level.GameType.CREATIVE);
		player.setYRot(Direction.WEST.toYRot()); // (looking west: its front east)
		var item = new net.minecraft.world.item.ItemStack(ModBlocks.ROBOTIC_PISTON);
		player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, item);
		BlockPos cable = helper.absolutePos(PISTON.below());
		player.gameMode.useItemOn(player, helper.getLevel(), item, net.minecraft.world.InteractionHand.MAIN_HAND,
			new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(cable).add(0, 0.5, 0), Direction.UP, cable, false));
		helper.assertBlockProperty(PISTON, RoboticPistonBlock.FACING, Direction.EAST);
		helper.assertBlockProperty(PISTON, RoboticPistonBlock.PORT, Direction.DOWN);
		RoboticPistonBlockEntity piston = helper.getBlockEntity(PISTON, RoboticPistonBlockEntity.class);
		piston.device().extend(new Arguments(List.of("front")));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, PISTON.east()))
			.thenWaitUntil(() -> helper.assertTrue(!piston.device().busy(), "out"))
			.thenExecute(() -> piston.device().extend(new Arguments(List.of("left"))))
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, PISTON.north()))
			.thenSucceed();
	}
}
