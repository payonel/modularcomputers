package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.block.ModBlocks;
import com.payonel.modularcomputers.block.RoboticPistonBlock;
import com.payonel.modularcomputers.device.PistonCard;
import com.payonel.modularcomputers.device.RoboticPiston;
import com.payonel.modularcomputers.entity.BotGolem;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.menu.CaseMenu;
import com.payonel.modularcomputers.runtime.Arguments;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** A robot with a piston card pushes blocks as a robotic piston does (the user's, 2027-01-02), and isn't pushed by its own arms. */
public class GolemPistonGameTest {
	/** Where it stands (BotGolemGameTest's start), facing east: its left north, its right south. */
	private static final BlockPos START = new BlockPos(1, 1, 1);
	/** Ticks for an arm to come out and go back, and more. */
	private static final int SETTLED = RoboticPistonBlock.ARM_TICKS * 3;

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	/** A golem with a card, its program waiting. */
	private static BotGolem golem(GameTestHelper helper, Item card) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		golem.board().parts().setItem(CaseMenu.EXP_SLOTS + 1, new ItemStack(card));
		return golem;
	}

	private static PistonCard card(BotGolem golem) {
		return golem.board().cards().stream().filter(PistonCard.class::isInstance).map(PistonCard.class::cast).findFirst().orElseThrow();
	}

	/** It's where it stood: no arm moved it. */
	private static void standsStill(GameTestHelper helper, BotGolem golem, Vec3 stood) {
		helper.assertTrue(golem.position().distanceTo(stood) < 0.001, "it stands where it stood: " + golem.position() + ", not " + stood);
	}

	/** A golem whose arm is held out in front of it, then {@code then}, and its arm's in. */
	private static void withItsArmOut(GameTestHelper helper, Consumer<BotGolem> then) {
		BotGolem golem = golem(helper, ModItems.PISTON_CARD);
		helper.startSequence()
			.thenExecuteAfter(3, () -> card(golem).extend(args("front")))
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, START.east()))
			.thenIdle(SETTLED)
			.thenExecute(() -> {
				helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, START.east()); // (it stays out)
				then.accept(golem);
			})
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.AIR, START.east()))
			.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void itPushesABlockOnEachFaceAndStaysWhereItStands(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.PISTON_CARD);
		Map<String, BlockPos> faces = Map.of("front", START.east(), "right", START.south(), "up", START.above());
		faces.values().forEach(at -> helper.setBlock(at, Blocks.STONE));
		Vec3[] stood = new Vec3[1];
		var sequence = helper.startSequence().thenExecuteAfter(3, () -> {
			stood[0] = golem.position();
		});
		faces.forEach((face, at) -> {
			BlockPos beyond = at.offset(at.subtract(START));
			sequence
				.thenExecute(() -> helper.assertTrue(Queued.started(card(golem).push(args(face))), "a push: its number"))
				.thenWaitUntil(() -> {
					helper.assertBlockPresent(Blocks.STONE, beyond);
					helper.assertBlockPresent(Blocks.AIR, at); // (its arm's back)
				})
				.thenWaitUntil(() -> helper.assertTrue(!card(golem).busy(), "over"))
				.thenExecute(() -> {
					Object end = Queued.next(card(golem));
					helper.assertTrue(Objects.equals(end, Map.of("event", "push", "ok", true)), "pushed: " + end);
					standsStill(helper, golem, stood[0]);
				});
		});
		sequence.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void whatWontMoveBlocksIt(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.PISTON_CARD);
		helper.setBlock(START.east(), Blocks.OBSIDIAN);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				card(golem).push(args("front"));
				Object end = GameTests.withoutCall(Queued.next(card(golem)));
				helper.assertTrue(Objects.equals(end, Map.of("event", "push", "ok", false, "why", "blocked", "name", "minecraft:obsidian", "face", "front")), "blocked: " + end);
			})
			.thenSucceed();
	}

	/** How many blocks a move pays for: those it moves, or when it fails, those it pushed on (the user's, 2027-01-02). */
	@GameTest
	public void aMoveCountsTheBlocksItMovesOrTriesTo(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.STICKY_PISTON_CARD);
		Direction front = Direction.EAST;
		helper.assertValueEqual(move(golem, front, RoboticPiston.Motion.EXTEND), RoboticPiston.Moved.done(0), "its arm alone");
		helper.assertValueEqual(move(golem, front, RoboticPiston.Motion.EXTEND), RoboticPiston.Moved.ALREADY, "out already");
		helper.assertValueEqual(move(golem, front, RoboticPiston.Motion.RETRACT), RoboticPiston.Moved.done(0), "back, pulling nothing");
		for (int i = 1; i <= 3; i++) {
			helper.setBlock(START.east(i), Blocks.STONE);
		}
		helper.setBlock(START.east(4), Blocks.OBSIDIAN);
		helper.assertValueEqual(move(golem, front, RoboticPiston.Motion.PUSH), RoboticPiston.Moved.cannotPush(3), "three that wouldn't go");
		helper.setBlock(START.east(4), Blocks.AIR);
		helper.assertValueEqual(move(golem, front, RoboticPiston.Motion.EXTEND), RoboticPiston.Moved.done(3), "three");
		helper.assertValueEqual(move(golem, Direction.UP, RoboticPiston.Motion.PUSH), RoboticPiston.Moved.done(0), "nothing over it");
		helper.startSequence()
			.thenExecuteAfter(SETTLED, () -> helper.assertValueEqual(move(golem, front, RoboticPiston.Motion.RETRACT), RoboticPiston.Moved.done(1), "one pulled back"))
			.thenSucceed();
	}

	/** A sticky card's push pays for the block its arm brings back too. */
	@GameTest(maxTicks = 100)
	public void whatAStickyArmBringsBackIsPaidFor(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.STICKY_PISTON_CARD);
		helper.setBlock(START.east(), Blocks.STONE);
		long push = com.payonel.modularcomputers.config.ModConfig.costs().pistonPush();
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				golem.board().pressPower(); // (off: its board collects nothing of it, the test does)
				card(golem).power().supply(this);
				golem.arms().move(Direction.EAST, RoboticPiston.Motion.PUSH, true);
			})
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.STONE, START.east(2)))
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.STONE, START.east()))
			.thenExecute(() -> helper.assertValueEqual(card(golem).power().collect(0), push, "one block back"))
			.thenSucceed();
	}

	private static RoboticPiston.Moved move(BotGolem golem, Direction side, RoboticPiston.Motion motion) {
		return golem.arms().move(side, motion, true);
	}

	/** In the air a push that won't go is only blocked: the robot stays where it is, its next command too. */
	@GameTest(maxTicks = 200)
	public void whatWontMoveBlocksItInTheAirTooAndItStaysWhereItIs(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.PISTON_CARD);
		helper.setBlock(START.east().above(2), Blocks.OBSIDIAN);
		Vec3[] hovering = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertTrue(Queued.started(golem.robotics().fly(args(0L, 0L, 2L))), "up"))
			.thenWaitUntil(() -> helper.assertTrue(golem.flying() && !golem.robotics().busy(), "hovering"))
			.thenExecute(() -> {
				hovering[0] = golem.position();
				card(golem).push(args("front"));
				Object end = GameTests.withoutCall(Queued.next(card(golem)));
				helper.assertTrue(Objects.equals(end, Map.of("event", "push", "ok", false, "why", "blocked", "name", "minecraft:obsidian", "face", "front")), "blocked: " + end);
			})
			.thenIdle(SETTLED)
			.thenExecute(() -> {
				standsStill(helper, golem, hovering[0]);
				helper.assertTrue(!golem.robotics().offSpot(), "no drift: " + golem.robotics().drift());
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void aStickyOnePullsBackWhatItPushed(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.STICKY_PISTON_CARD);
		helper.setBlock(START.east(), Blocks.STONE);
		helper.startSequence()
			.thenExecuteAfter(3, () -> card(golem).push(args("front")))
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.STONE, START.east(2)))
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.STONE, START.east()))
			.thenSucceed();
	}

	/** It walks the way its arm was out: the arm's in before its first step. */
	@GameTest(maxTicks = 200)
	public void itsArmComesInAsItWalks(GameTestHelper helper) {
		withItsArmOut(helper, golem -> golem.robotics().walk(args(2L)));
	}

	@GameTest(maxTicks = 200)
	public void itsArmComesInAsItTurns(GameTestHelper helper) {
		withItsArmOut(helper, golem -> golem.robotics().turn(args("left")));
	}

	@GameTest(maxTicks = 200)
	public void itsArmGoesAsItDoes(GameTestHelper helper) {
		withItsArmOut(helper, golem -> golem.remove(Entity.RemovalReason.DISCARDED));
	}

	@GameTest(maxTicks = 200)
	public void itsArmComesInAsItsCardIsTakenOut(GameTestHelper helper) {
		withItsArmOut(helper, golem -> golem.board().parts().setItem(CaseMenu.EXP_SLOTS + 1, ItemStack.EMPTY));
	}

	@GameTest(maxTicks = 200)
	public void itsArmComesInAsItsToldTo(GameTestHelper helper) {
		withItsArmOut(helper, golem -> helper.assertTrue(!card(golem).retract(args("front")).failed(), "retract"));
	}

	/** Gone as its arm slides out, it leaves none. */
	@GameTest(maxTicks = 100)
	public void goneAsItsArmSlidesOutItLeavesNone(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.PISTON_CARD);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				card(golem).extend(args("front"));
				helper.assertBlockPresent(Blocks.MOVING_PISTON, START.east());
				golem.remove(Entity.RemovalReason.DISCARDED);
			})
			.thenIdle(SETTLED)
			.thenExecute(() -> helper.assertBlockPresent(Blocks.AIR, START.east()))
			.thenSucceed();
	}

	/** Its arm broken is the arm alone: the robot's as it was, and can put it out again. */
	@GameTest(maxTicks = 200)
	public void itsArmBrokenLeavesItAsItWas(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.PISTON_CARD);
		helper.startSequence()
			.thenExecuteAfter(3, () -> card(golem).extend(args("front")))
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, START.east()))
			.thenExecuteAfter(SETTLED, () -> helper.getLevel().destroyBlock(helper.absolutePos(START.east()), true))
			.thenExecuteAfter(2, () -> {
				helper.assertBlockPresent(Blocks.AIR, START.east());
				helper.assertTrue(golem.isAlive() && golem.board().cards().stream().anyMatch(PistonCard.class::isInstance), "it has its card");
				card(golem).extend(args("front"));
			})
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, START.east()))
			.thenSucceed();
	}

	/** An arm held out stays out through a save and a load of its robot. */
	@GameTest(maxTicks = 200)
	public void anArmHeldOutOutlastsASave(GameTestHelper helper) {
		BotGolem golem = golem(helper, ModItems.PISTON_CARD);
		BotGolem[] loaded = new BotGolem[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> card(golem).extend(args("front")))
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, START.east()))
			.thenExecuteAfter(SETTLED, () -> {
				var registries = helper.getLevel().registryAccess();
				var output = net.minecraft.world.level.storage.TagValueOutput.createWithContext(net.minecraft.util.ProblemReporter.DISCARDING, registries);
				golem.saveWithoutId(output);
				golem.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				loaded[0] = (BotGolem) golem.getType().create(helper.getLevel(), net.minecraft.world.entity.EntitySpawnReason.LOAD);
				loaded[0].load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, registries, output.buildResult()));
				helper.getLevel().addFreshEntity(loaded[0]);
			})
			.thenIdle(SETTLED)
			.thenExecute(() -> {
				helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, START.east());
				helper.assertTrue(!card(loaded[0]).retract(args("front")).failed(), "retract");
			})
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.AIR, START.east()))
			.thenSucceed();
	}
}
