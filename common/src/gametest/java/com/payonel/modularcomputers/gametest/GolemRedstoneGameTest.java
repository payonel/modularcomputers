package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.device.RedstoneCard;
import com.payonel.modularcomputers.entity.BotGolem;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.menu.CaseMenu;
import com.payonel.modularcomputers.runtime.Arguments;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;

/**
 * A redstone card in a robot sets and reads redstone round the robot (the user's, 2027-01-02: the card emits it,
 * round whatever holds it), at the robot's faces, wherever it goes and however it turns.
 */
public class GolemRedstoneGameTest {
	/** Where it stands (BotGolemGameTest's start), facing east: its left north, its right south. */
	private static final BlockPos START = new BlockPos(1, 1, 1);
	/** How far it walks, in blocks. */
	private static final int WALK = 2;

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	/** A golem with a redstone card, its program waiting. */
	private static BotGolem golem(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		golem.board().parts().setItem(CaseMenu.EXP_SLOTS + 1, new ItemStack(ModItems.REDSTONE_CARD));
		return golem;
	}

	private static RedstoneCard card(BotGolem golem) {
		return golem.board().cards().stream().filter(RedstoneCard.class::isInstance).map(RedstoneCard.class::cast).findFirst().orElseThrow();
	}

	private static long level(BotGolem golem, String face) {
		return (Long) ((Map<?, ?>) ((Map<?, ?>) card(golem).get(args()).first()).get(face)).get("level");
	}

	private static void lit(GameTestHelper helper, BlockPos lamp, boolean lit) {
		helper.assertBlockProperty(lamp, RedstoneLampBlock.LIT, lit);
	}

	@GameTest(maxTicks = 300)
	public void whatItsCardPutsOutGoesWhereItWalksAndTurnsAsItTurns(GameTestHelper helper) {
		BotGolem golem = golem(helper);
		BlockPos first = START.north();
		BlockPos next = START.east(WALK).north();
		BlockPos across = START.east(WALK).south();
		helper.setBlock(first, Blocks.REDSTONE_LAMP);
		helper.setBlock(next, Blocks.REDSTONE_LAMP);
		helper.setBlock(across, Blocks.REDSTONE_LAMP);
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertTrue(!card(golem).set(args(Map.of("left", Map.of("powered", 15L)))).failed(), "set"))
			.thenWaitUntil(() -> lit(helper, first, true))
			.thenExecute(() -> {
				lit(helper, next, false);
				golem.robotics().walk(args((long) WALK));
			})
			.thenWaitUntil(() -> {
				lit(helper, next, true);
				lit(helper, first, false);
				lit(helper, across, false);
			})
			.thenWaitUntil(() -> helper.assertTrue(!golem.robotics().busy(), "walked"))
			.thenExecute(() -> golem.robotics().turn(args("around")))
			.thenWaitUntil(() -> {
				lit(helper, across, true);
				lit(helper, next, false);
			})
			.thenExecute(() -> golem.remove(Entity.RemovalReason.DISCARDED)) // (picked up, or gone: a power cut)
			.thenWaitUntil(() -> lit(helper, across, false))
			.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void itsCardReadsWhatsAtItsFacesAsItTurns(GameTestHelper helper) {
		BotGolem golem = golem(helper);
		helper.setBlock(START.north(), Blocks.REDSTONE_BLOCK);
		List<Map<?, ?>> events = new ArrayList<>();
		helper.onEachTick(() -> {
			Object event;
			while (golem.board().cards().stream().anyMatch(RedstoneCard.class::isInstance) && (event = Queued.next(card(golem))) != null) {
				events.add((Map<?, ?>) event);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(level(golem, "left") == 15, "on its left"))
			.thenExecuteAfter(3, () -> {
				events.clear();
				golem.robotics().turnTo(args(90L)); // (it believes it faces 0: to its right)
			})
			.thenWaitUntil(() -> helper.assertTrue(level(golem, "back") == 15 && level(golem, "left") == 0, "behind it now"))
			.thenExecute(() -> {
				helper.assertTrue(events.stream().anyMatch(e -> "back".equals(e.get("face")) && Long.valueOf(15).equals(e.get("level"))), "came behind it: " + events);
				helper.assertTrue(events.stream().anyMatch(e -> "left".equals(e.get("face")) && Long.valueOf(0).equals(e.get("level"))), "left its left: " + events);
			})
			.thenSucceed();
	}

	/** Dust and a computer's card hear it as they hear a block. */
	@GameTest(maxTicks = 100)
	public void dustBesideItCarriesItsSignal(GameTestHelper helper) {
		BotGolem golem = golem(helper);
		helper.setBlock(START.north(), Blocks.REDSTONE_WIRE);
		helper.setBlock(START.north().east(), Blocks.REDSTONE_WIRE);
		helper.setBlock(START.north().east(2), Blocks.REDSTONE_LAMP);
		helper.startSequence()
			.thenExecuteAfter(3, () -> card(golem).set(args(Map.of("left", Map.of("powered", 7L)))))
			.thenWaitUntil(() -> {
				helper.assertBlockProperty(START.north(), RedstoneWireBlock.POWER, 7);
				helper.assertBlockProperty(START.north().east(), RedstoneWireBlock.POWER, 6);
				lit(helper, START.north().east(2), true);
			})
			.thenExecute(() -> card(golem).set(args(Map.of("left", Map.of("powered", 0L)))))
			.thenWaitUntil(() -> lit(helper, START.north().east(2), false))
			.thenSucceed();
	}

	/**
	 * Down reaches the dust it stands on (the user's, 2027-01-02), as well as the block below: read, and powered, on a
	 * floor that carries no redstone itself; and the dust goes dark as it walks off it.
	 */
	@GameTest(maxTicks = 300)
	public void downReadsAndPowersTheDustItStandsOn(GameTestHelper helper) {
		BotGolem golem = golem(helper);
		helper.setBlock(START.below(), Blocks.GLOWSTONE); // (no conductor: nothing comes through it)
		helper.setBlock(START, Blocks.REDSTONE_WIRE);
		helper.setBlock(START.north(), Blocks.REDSTONE_WIRE);
		helper.setBlock(START.south(), Blocks.REDSTONE_BLOCK);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(level(golem, "down") == 15, "the dust's: " + level(golem, "down")))
			.thenExecute(() -> helper.setBlock(START.south(), Blocks.AIR))
			.thenWaitUntil(() -> helper.assertTrue(level(golem, "down") == 0, "dark: " + level(golem, "down")))
			.thenExecute(() -> card(golem).set(args(Map.of("down", Map.of("powered", 9L)))))
			.thenWaitUntil(() -> {
				helper.assertBlockProperty(START, RedstoneWireBlock.POWER, 9);
				helper.assertBlockProperty(START.north(), RedstoneWireBlock.POWER, 8);
			})
			.thenExecute(() -> golem.robotics().walk(args((long) WALK)))
			.thenWaitUntil(() -> helper.assertBlockProperty(START, RedstoneWireBlock.POWER, 0))
			.thenSucceed();
	}
}
