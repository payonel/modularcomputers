package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.entity.BotGolem;
import com.payonel.modularcomputers.machine.Program;
import com.payonel.modularcomputers.runtime.Result;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;

/**
 * A golem's senses and hand, without cards: it scans the six spaces round it at once, in its own
 * frame; uses what it holds on a space (places a block, flips a lever); breaks a block with a tool
 * in a player's time, catching what it drops (its off hand, with no storage; what it can't, its
 * event says); hits a mob with a weapon; takes from a chest and puts back; and on its legs
 * it presses a pressure plate.
 */
public class GolemHandsGameTest {
	/** Where it stands (BotGolemGameTest's start), facing east: its front east, its left north, its right south, its back west. */
	private static final BlockPos AT = new BlockPos(1, 1, 1);
	private static final BlockPos FRONT = AT.east();
	private static final BlockPos LEFT = AT.north();
	private static final BlockPos RIGHT = AT.south();
	private static final BlockPos BACK = AT.west();

	/** A program that makes these calls on its robotics device, one after another, keeping each answer; then each event it hears. */
	private static Program calling(List<Object> answers, Object[]... calls) {
		return board -> {
			for (Object[] call : calls) {
				Object[] args = java.util.Arrays.copyOfRange(call, 1, call.length);
				Result answer = board.invoke(BotGolemGameTest.ROBOTICS, (String) call[0], args);
				synchronized (answers) {
					answers.add(answer.failed() ? "refused: " + answer.error() : answer.first() == null ? "nil" : answer.first());
				}
			}
			while (true) {
				board.waitForInterrupt(1000, BotGolemGameTest.ROBOTICS);
				for (Object event : Queued.all(board, BotGolemGameTest.ROBOTICS, "actions", "events")) {
					synchronized (answers) {
						answers.add(event);
					}
				}
			}
		};
	}

	private static Object[] call(String method, Object... args) {
		Object[] call = new Object[args.length + 1];
		call[0] = method;
		System.arraycopy(args, 0, call, 1, args.length);
		return call;
	}

	private static BotGolem start(GameTestHelper helper, List<Object> answers, Object[]... calls) {
		BotGolem golem = BotGolemGameTest.golem(helper, calling(answers, calls));
		helper.runAfterDelay(1, () -> golem.board().pressPower());
		return golem;
	}

	/** Asserts a value (which may be nil) is what's expected (the game's assertValueEqual fails on a null). */
	private static void same(GameTestHelper helper, Object got, Object expected, String what) {
		helper.assertTrue(java.util.Objects.equals(got, expected), what + ": expected " + expected + ", got " + got);
	}

	private static List<Object> copy(List<Object> answers) {
		synchronized (answers) {
			return new ArrayList<>(answers);
		}
	}

	/** A space's own block in a scan: its last thing (its creatures and items come first). */
	private static Map<?, ?> block(Map<?, ?> scan, String face) {
		List<?> things = (List<?>) scan.get(face);
		return (Map<?, ?>) things.getLast();
	}

	@GameTest(maxTicks = 200)
	public void aScanSeesTheSixSpacesRoundItAtOnceInItsOwnFrame(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST)); // facing it
		helper.setBlock(LEFT, Blocks.WATER);
		helper.setBlock(RIGHT, Blocks.OAK_LOG);
		helper.spawn(EntityTypes.PIG, BACK).setNoAi(true); // (it stays in the space it's scanned in: a pig left to wander may walk out first)
		List<Object> answers = new ArrayList<>();
		start(helper, answers, call("scan"));
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			helper.assertTrue(!got.isEmpty() && got.getFirst() instanceof Map<?, ?>, "a scan: " + got);
			Map<?, ?> scan = (Map<?, ?>) got.getFirst();
			Map<?, ?> front = block(scan, "front");
			same(helper, front.get("kind"), "block", "front");
			same(helper, front.get("name"), "minecraft:chest", "front");
			same(helper, front.get("id"), "", "a block has no id of its own");
			same(helper, front.get("at"), Map.of("forward", 1.0, "right", 0.0, "up", 0.0), "where: its front, in its frame");
			same(helper, ((Map<?, ?>) front.get("state")).get("facing"), "back", "the chest faces it: its facing in its frame");
			same(helper, ((Number) front.get("container")).intValue(), 27, "a chest's slots");
			Map<?, ?> left = block(scan, "left");
			same(helper, left.get("kind"), "fluid", "left: " + left);
			same(helper, left.get("name"), "minecraft:water", "left");
			same(helper, left.get("source"), true, "left");
			same(helper, block(scan, "right").get("name"), "minecraft:oak_log", "right");
			List<?> back = (List<?>) scan.get("back");
			same(helper, back.size(), 2, "back: the pig, then the space's block: " + back);
			Map<?, ?> pig = (Map<?, ?>) back.getFirst();
			same(helper, pig.get("kind"), "entity", "back: " + back);
			same(helper, pig.get("name"), "minecraft:pig", "back");
			helper.assertTrue(pig.get("id") instanceof String id && !id.isEmpty(), "its own id: " + pig);
			same(helper, block(scan, "back").get("kind"), "air", "and the air it stands in");
			same(helper, block(scan, "up").get("kind"), "air", "up");
			same(helper, block(scan, "up").get("name"), "minecraft:air", "air is a block: its name");
			same(helper, block(scan, "down").get("name"), "minecraft:stone", "down: the floor");
		});
	}

	@GameTest(maxTicks = 200)
	public void itPlacesWhatItHoldsAndFlipsALever(GameTestHelper helper) {
		helper.setBlock(LEFT, Blocks.LEVER.defaultBlockState().setValue(LeverBlock.FACE, AttachFace.FLOOR));
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("use", "front"), call("use", "left"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.COBBLESTONE, 2));
		helper.succeedWhen(() -> {
			helper.assertBlockPresent(Blocks.COBBLESTONE, FRONT);
			same(helper, golem.getMainHandItem().getCount(), 1, "one used");
			helper.assertTrue(helper.getBlockState(LEFT).getValue(LeverBlock.POWERED), "the lever's flipped: " + copy(answers));
			same(helper, copy(answers).subList(0, 2), List.of("placed", "used"), "its answers");
		});
	}

	/** A click the game does nothing with (an empty hand on stone) is no failure: its answer says nothing came of it. */
	@GameTest(maxTicks = 200)
	public void aUseTheGameDoesNothingWithAnswersNothing(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.STONE);
		List<Object> answers = new ArrayList<>();
		start(helper, answers, call("use", "front"));
		helper.succeedWhen(() -> same(helper, copy(answers).stream().findFirst().orElse(null), com.payonel.modularcomputers.device.RoboticsDevice.NOTHING, "its answer"));
	}

	@GameTest(maxTicks = 200)
	public void itBreaksALogWithAnAxeAndCatchesItInItsOffHandWithNoStorage(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.OAK_LOG);
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_AXE));
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			same(helper, got.size() > 1 ? got.get(1) : null, Map.of("event", "swing", "ok", true, "result", Map.of("kind", "block", "name", "minecraft:oak_log", "id", "", "kept", 1L, "dropped", 0L)), "its event: " + got);
			helper.assertBlockPresent(Blocks.AIR, FRONT);
			helper.assertTrue(golem.getMainHandItem().getDamageValue() == 1, "the axe wore");
			// No storage: its off hand caught the log, in the background.
			helper.assertTrue(golem.getOffhandItem().is(Items.OAK_LOG), "the log in its off hand: " + golem.getOffhandItem());
			helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(helper.absolutePos(FRONT)).inflate(1)).isEmpty(),
				"nothing left in the world");
		});
	}

	@GameTest(maxTicks = 200)
	public void whatItCantKeepStaysInTheWorldAndItsEventSaysSo(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.OAK_LOG);
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_AXE));
		golem.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.APPLE));
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			same(helper, got.size() > 1 ? got.get(1) : null, Map.of("event", "swing", "ok", true, "result", Map.of("kind", "block", "name", "minecraft:oak_log", "id", "", "kept", 0L, "dropped", 1L)),
				"its event: " + got);
			helper.assertTrue(golem.getOffhandItem().is(Items.APPLE), "its off hand kept its apple");
			helper.assertTrue(!helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(helper.absolutePos(FRONT)).inflate(1),
				item -> item.getItem().is(Items.OAK_LOG)).isEmpty(), "the log stayed in the world");
		});
	}

	/** A swing puts out fire, as a player's does: it's a block that breaks at once and drops nothing. */
	@GameTest(maxTicks = 200)
	public void aSwingPutsOutFire(GameTestHelper helper) {
		helper.setBlock(FRONT.below(), Blocks.NETHERRACK); // (fire on it never goes out by itself)
		helper.setBlock(FRONT, Blocks.FIRE);
		List<Object> answers = new ArrayList<>();
		start(helper, answers, call("swing", "front"));
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			same(helper, got.size() > 1 ? got.get(1) : null, Map.of("event", "swing", "ok", true, "result", Map.of("kind", "block", "name", "minecraft:fire", "id", "", "kept", 0L, "dropped", 0L)),
				"its event: " + got);
			helper.assertBlockPresent(Blocks.AIR, FRONT);
		});
	}

	/**
	 * A swing hits a block as a player's does, before it breaks it: redstone ore glows at a touch. Another item in
	 * its hand, it begins again, and hits it again. (A dragon egg jumps away at a hit: too far for a test's own place.)
	 */
	@GameTest(maxTicks = 300)
	public void aSwingHitsABlockAsAPlayersBeforeItBreaksIt(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.REDSTONE_ORE);
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertBlockProperty(FRONT, BlockStateProperties.LIT, true))
			.thenExecute(() -> {
				helper.assertTrue(golem.robotics().state().equals("breaking"), "it's breaking it still");
				helper.setBlock(FRONT, Blocks.REDSTONE_ORE);
				golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STICK));
			})
			.thenWaitUntil(() -> helper.assertBlockProperty(FRONT, BlockStateProperties.LIT, true))
			.thenSucceed();
	}

	/** What no player breaks (bedrock) isn't refused at the call (the user's: a call fails only when it can't be given): its end says unbreakable, at once. */
	@GameTest(maxTicks = 200)
	public void bedrockIsUnbreakableAndItsSwingsEndSaysSo(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.BEDROCK);
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_PICKAXE));
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			helper.assertTrue(!got.isEmpty() && got.getFirst() instanceof Long, "its answer, the action's number: " + got);
			same(helper, got.size() > 1 ? got.get(1) : null, Map.of("event", "swing", "ok", false, "why", "unbreakable", "name", "minecraft:bedrock", "id", "",
				"at", Map.of("forward", 1L, "right", 0L, "up", 0L), "call", Map.of("args", List.of("front"), "progress", 0L)), "its event: " + got);
			helper.assertBlockPresent(Blocks.BEDROCK, FRONT);
		});
	}

	/**
	 * The game refusing a break done (as a protected place does a player's: the cracks finish and the
	 * block stays) is unbreakable too, its call's progress the whole break: a debug stick breaks nothing.
	 */
	@GameTest(maxTicks = 400)
	public void aBreakTheGameRefusesAtItsEndIsUnbreakable(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.OAK_LOG);
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DEBUG_STICK));
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			same(helper, got.size() > 1 ? got.get(1) : null, Map.of("event", "swing", "ok", false, "why", "unbreakable", "name", "minecraft:oak_log", "id", "",
				"at", Map.of("forward", 1L, "right", 0L, "up", 0L), "call", Map.of("args", List.of("front"), "progress", 1L)), "its event: " + got);
			helper.assertBlockPresent(Blocks.OAK_LOG, FRONT);
		});
	}

	@GameTest(maxTicks = 200)
	public void breakingStoneWithAPickaxeTakesAPlayersTime(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.STONE);
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.WOODEN_PICKAXE));
		long[] began = {-1};
		helper.onEachTick(() -> {
			if (began[0] < 0 && golem.robotics().state().equals("breaking")) {
				began[0] = helper.getTick();
			}
		});
		helper.succeedWhen(() -> {
			helper.assertBlockPresent(Blocks.AIR, FRONT);
			// A wooden pickaxe on stone: 1.5 hardness, speed 2, the right tool: 2 / 1.5 / 30 a tick, so 23 ticks.
			long took = helper.getTick() - began[0];
			helper.assertTrue(began[0] >= 0 && took >= 22, "it took a player's time: " + took + " ticks");
		});
	}

	/**
	 * Fluids are air to it (the user's, 2026-11-13): under water its tools work as on land, a stone
	 * broken in a player's dry time (a player's eyes under water would take five times it).
	 */
	@GameTest(maxTicks = 300)
	public void underWaterItBreaksStoneInAPlayersDryTime(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.STONE);
		for (BlockPos wet : List.of(AT, AT.above(), AT.above(2), FRONT.above(), FRONT.above(2), BACK, BACK.above(), BACK.above(2))) {
			helper.setBlock(wet, Blocks.WATER); // (over its head, as deep as its eyes and the stone's top)
		}
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.WOODEN_PICKAXE));
		long[] began = {-1};
		helper.onEachTick(() -> {
			if (began[0] < 0 && golem.robotics().state().equals("breaking")) {
				began[0] = helper.getTick();
			}
		});
		helper.succeedWhen(() -> {
			helper.assertBlockPresent(Blocks.AIR, FRONT);
			// As breakingStoneWithAPickaxeTakesAPlayersTime: 23 ticks, seen from the tick after it began.
			long took = helper.getTick() - began[0];
			helper.assertTrue(began[0] >= 0 && took >= DRY_BREAK_TICKS - 1 && took <= DRY_BREAK_TICKS + 1, "a dry break's time: " + took + " ticks");
		});
	}

	/** How long a wooden pickaxe takes on stone, dry, in ticks (2 / 1.5 / 30 a tick). */
	private static final int DRY_BREAK_TICKS = 23;

	@GameTest(maxTicks = 200)
	public void aBlockWhoseStateChangesWhileItsBrokenStillBreaks(GameTestHelper helper) {
		// Leaves by a log: the log goes as it starts, so the leaves' distance changes under it (a tree cut).
		// Persistent: their state still changes, but they never decay mid-break (a random tick's race).
		helper.setBlock(FRONT, Blocks.OAK_LEAVES.defaultBlockState().setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true));
		helper.setBlock(FRONT.east(), Blocks.OAK_LOG);
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.WOODEN_SWORD));
		boolean[] cut = {false};
		helper.onEachTick(() -> {
			if (!cut[0] && golem.robotics().state().equals("breaking")) {
				cut[0] = true;
				helper.setBlock(FRONT.east(), Blocks.AIR);
			}
		});
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			helper.assertTrue(got.size() > 1 && got.get(1) instanceof Map<?, ?> event && "swing".equals(event.get("event")) && Boolean.TRUE.equals(event.get("ok")), "it broke them: " + got);
			helper.assertBlockPresent(Blocks.AIR, FRONT);
		});
	}

	@GameTest(maxTicks = 200)
	public void itHitsAMobWithAWeapon(GameTestHelper helper) {
		Pig pig = helper.spawn(EntityTypes.PIG, FRONT);
		pig.setNoAi(true);
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("swing", "front"));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			helper.assertTrue(!got.isEmpty() && got.getFirst() instanceof Long, "its answer, the action's number: " + got);
			same(helper, got.size() > 1 ? got.get(1) : null, Map.of("event", "swing", "ok", true, "result",
				Map.of("kind", "entity", "name", "minecraft:pig", "id", pig.getStringUUID(), "kept", 0L, "dropped", 0L)), "its end, at once: what it hit (every swing ends the same way)");
			// An iron sword's 6, full strength: a pig's 10 down to 4 (a bare hand's 1 would leave 9).
			helper.assertTrue(pig.getHealth() <= 4.0f, "hit with the sword's damage: " + pig.getHealth());
		});
	}

	@GameTest(maxTicks = 200)
	public void itTakesFromAChestAndPutsBack(GameTestHelper helper) {
		helper.setBlock(FRONT, Blocks.CHEST);
		ChestBlockEntity chest = (ChestBlockEntity) helper.getBlockEntity(FRONT, ChestBlockEntity.class);
		chest.setItem(4, new ItemStack(Items.APPLE, 5));
		List<Object> answers = new ArrayList<>();
		BotGolem golem = start(helper, answers, call("contents", "front"), call("take", "front"), call("store", "front", 2L));
		helper.succeedWhen(() -> {
			List<Object> got = copy(answers);
			helper.assertTrue(got.size() >= 3 && got.get(0) instanceof List<?>, "its answers: " + got);
			List<?> contents = (List<?>) got.get(0);
			same(helper, ((Number) ((Map<?, ?>) contents.getFirst()).get("slot")).intValue(), 5, "the apples' slot, from 1");
			same(helper, ((Number) got.get(1)).intValue(), 5, "took all 5");
			same(helper, got.get(2), true, "put 2 back, none of them left");
			helper.assertTrue(golem.getMainHandItem().is(Items.APPLE) && golem.getMainHandItem().getCount() == 3, "3 in hand");
			int inChest = 0;
			for (int slot = 0; slot < chest.getContainerSize(); slot++) {
				inChest += chest.getItem(slot).is(Items.APPLE) ? chest.getItem(slot).getCount() : 0;
			}
			same(helper, inChest, 2, "2 in the chest");
		});
	}

	@GameTest(maxTicks = 100)
	public void onItsLegsItPressesAPressurePlate(GameTestHelper helper) {
		helper.setBlock(AT, Blocks.STONE_PRESSURE_PLATE);
		BotGolemGameTest.golem(helper, board -> {
		});
		helper.succeedWhen(() -> helper.assertTrue(helper.getBlockState(AT).getValue(PressurePlateBlock.POWERED), "the plate's pressed"));
	}

	/** An item says how many it is and the most a stack of it holds, what's in its hand as what's in a container. */
	@GameTest(maxTicks = 100)
	public void anItemSaysTheMostAStackOfItHolds(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false); // (facing east)
		BlockPos chest = golem.blockPosition().subtract(helper.absolutePos(BlockPos.ZERO)).east();
		helper.setBlock(chest, Blocks.CHEST);
		helper.getBlockEntity(chest, net.minecraft.world.level.block.entity.ChestBlockEntity.class).setItem(0, new ItemStack(Items.ENDER_PEARL, 10));
		golem.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_PICKAXE));
		helper.startSequence()
			.thenIdle(5)
			.thenExecute(() -> {
				var hand = (java.util.Map<?, ?>) golem.robotics().held(new com.payonel.modularcomputers.runtime.Arguments(java.util.List.of())).first();
				helper.assertTrue(java.util.Objects.equals(hand.get("maxCount"), 1L), "a tool's: " + hand);
				var slots = (java.util.List<?>) golem.robotics().contents(new com.payonel.modularcomputers.runtime.Arguments(java.util.List.of())).first();
				var pearls = (java.util.Map<?, ?>) slots.getFirst();
				helper.assertTrue(java.util.Objects.equals(pearls.get("count"), 10L) && java.util.Objects.equals(pearls.get("maxCount"), 16L), "the pearls': " + pearls);
			})
			.thenSucceed();
	}
}
