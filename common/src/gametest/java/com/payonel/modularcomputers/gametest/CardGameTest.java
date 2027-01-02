package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.block.CaseBlock;
import com.payonel.modularcomputers.block.CaseBlockEntity;
import com.payonel.modularcomputers.block.ModBlocks;
import com.payonel.modularcomputers.device.MotionSensorCard;
import com.payonel.modularcomputers.device.RedstoneCard;
import com.payonel.modularcomputers.device.WeatherCard;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.menu.CaseMenu;
import com.payonel.modularcomputers.runtime.Arguments;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneLampBlock;

/** Cards that work where they're installed (user design, 2026-10-13): redstone, weather, motion. */
public class CardGameTest {
	private static final BlockPos POS = new BlockPos(4, 2, 4);
	/** How long the bell test waits between its bells, in ticks: past a bell's suppression. */
	private static final int BELL_GAP_TICKS = 20;
	/** How long the test computer's program waits at a time (it waits on, so its cards take data). */
	private static final double WAIT_SECONDS = 1000;

	/** A running computer (its program waits on: its devices take data only while one runs) with {@code card} in its first expansion slot. */
	@SuppressWarnings("unchecked")
	private static <T> T computerWith(GameTestHelper helper, Item card, Class<T> type) {
		helper.setBlock(POS, ModBlocks.TIER3_CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.SOUTH));
		CaseBlockEntity computer = helper.getBlockEntity(POS, CaseBlockEntity.class);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, new ItemStack(ModItems.EEPROM));
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		computer.parts().setItem(CaseMenu.EXP_SLOTS + 1, new ItemStack(card));
		TestPrograms.flash(computer, board -> {
			while (true) {
				board.waitForInterrupt(WAIT_SECONDS);
			}
		});
		computer.pressPower();
		return (T) computer.machine().board().bus().devices().stream().filter(type::isInstance).findFirst().orElseThrow();
	}

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	/** Null-safe, as assertValueEqual isn't (a null value crashes the test server). */
	private static void same(GameTestHelper helper, Object got, Object expected, String what) {
		helper.assertTrue(java.util.Objects.equals(got, expected), what + ": expected " + expected + ", got " + got);
	}

	/** A face's field, as the card answers it. */
	private static Object field(RedstoneCard card, String side, String field) {
		return ((Map<?, ?>) ((Map<?, ?>) card.get(args()).first()).get(side)).get(field);
	}

	private static Object level(RedstoneCard card, String side) {
		return field(card, side, "level");
	}

	@GameTest(maxTicks = 40)
	public void twoRedstoneCardsInABlockPutOutTheStrongestAndEachReadsTheOthers(GameTestHelper helper) {
		RedstoneCard first = computerWith(helper, ModItems.REDSTONE_CARD, RedstoneCard.class);
		CaseBlockEntity computer = helper.getBlockEntity(POS, CaseBlockEntity.class);
		computer.parts().setItem(CaseMenu.EXP_SLOTS + 2, new ItemStack(ModItems.REDSTONE_CARD));
		helper.setBlock(POS.east(), Blocks.REDSTONE_LAMP);
		RedstoneCard[] second = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(computer.machine().board().bus().devices().stream().filter(RedstoneCard.class::isInstance).count(),
				2L, "both cards on the bus"))
			.thenExecute(() -> {
				second[0] = computer.machine().board().bus().devices().stream().filter(RedstoneCard.class::isInstance)
					.map(RedstoneCard.class::cast).filter(card -> card != first).findFirst().orElseThrow();
				first.set(args(Map.of("left", Map.of("powered", 15L)))); // (applied at its next tick)
			})
			.thenWaitUntil(() -> helper.assertValueEqual(level(second[0], "left"), 15L, "the other card reads the first's signal"))
			.thenExecute(() -> helper.assertValueEqual(field(second[0], "left", "powered"), 0L, "but puts out none"))
			.thenWaitUntil(() -> helper.assertBlockProperty(POS.east(), RedstoneLampBlock.LIT, true))
			.thenSucceed();
	}

	@GameTest(maxTicks = 40)
	public void aRedstoneCardSetsAndReadsRedstoneOnItsBlocksFaces(GameTestHelper helper) {
		RedstoneCard card = computerWith(helper, ModItems.REDSTONE_CARD, RedstoneCard.class);
		helper.setBlock(POS.east(), Blocks.REDSTONE_LAMP);
		helper.assertTrue(!card.set(args(Map.of("left", Map.of("powered", 15L)))).failed(), "set its left (east: it faces south) to 15");
		helper.setBlock(POS.west(), Blocks.REDSTONE_BLOCK);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertBlockProperty(POS.east(), RedstoneLampBlock.LIT, true))
			.thenWaitUntil(() -> helper.assertValueEqual(level(card, "right"), 15L, "its right (west) reads 15"))
			.thenExecute(() -> {
				helper.assertTrue(Queued.waiting(card), "a change is an interrupt");
				List<Map<?, ?>> events = new ArrayList<>();
				Object event;
				while ((event = Queued.next(card)) != null) {
					events.add((Map<?, ?>) event);
				}
				helper.assertTrue(events.stream().anyMatch(e -> "right".equals(e.get("face")) && Long.valueOf(15).equals(e.get("level"))), "the change, as an event: " + events);
				helper.assertTrue(events.stream().anyMatch(e -> "set".equals(e.get("event")) && e.get("result") instanceof Map<?, ?> faces
					&& faces.get("left") instanceof Map<?, ?> left && Long.valueOf(15).equals(left.get("powered"))), "its own change: its set's end: " + events);
				helper.assertTrue(events.stream().noneMatch(e -> "left".equals(e.get("face"))), "and no face's event for it: " + events);
				card.set(args(Map.of("left", Map.of("powered", 0L))));
			})
			.thenWaitUntil(() -> helper.assertBlockProperty(POS.east(), RedstoneLampBlock.LIT, false))
			.thenSucceed();
	}

	@GameTest(maxTicks = 60)
	public void aCardsEventsAndOutputsOutlastASave(GameTestHelper helper) {
		RedstoneCard card = computerWith(helper, ModItems.REDSTONE_CARD, RedstoneCard.class);
		card.set(args(Map.of("left", Map.of("powered", 9L))));
		helper.setBlock(POS.west(), Blocks.REDSTONE_BLOCK);
		var registries = helper.getLevel().registryAccess();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(level(card, "right"), 15L, "the signal came in"))
			.thenExecute(() -> {
				helper.assertTrue(Queued.waiting(card), "the changes wait for the program");
				// Saved as the world is, then gone, and loaded again: a save isn't a power cut.
				net.minecraft.nbt.CompoundTag saved = helper.getBlockEntity(POS, CaseBlockEntity.class).saveWithoutMetadata(registries);
				helper.setBlock(POS, Blocks.AIR);
				helper.setBlock(POS, ModBlocks.TIER3_CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.SOUTH));
				CaseBlockEntity again = helper.getBlockEntity(POS, CaseBlockEntity.class);
				again.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, registries, saved));
				RedstoneCard loaded = again.machine().board().bus().devices().stream()
					.filter(RedstoneCard.class::isInstance).map(RedstoneCard.class::cast).findFirst().orElseThrow();
				helper.assertTrue(loaded != card, "a new card device, from the save");
				helper.assertValueEqual(field(loaded, "left", "powered"), 9L, "what it put out");
				List<Map<?, ?>> events = new ArrayList<>();
				Object event;
				while ((event = Queued.next(loaded)) != null) {
					events.add((Map<?, ?>) event);
				}
				helper.assertTrue(events.stream().anyMatch(e -> "right".equals(e.get("face")) && Long.valueOf(15).equals(e.get("level"))),
					"the events that waited: " + events);
			})
			.thenSucceed();
	}

	@GameTest
	public void aHubsCardsNameFacesFromTheHubsFront(GameTestHelper helper) {
		BlockPos hubPos = POS.west(2);
		helper.setBlock(hubPos, ModBlocks.EXPANSION_HUB.defaultBlockState().setValue(com.payonel.modularcomputers.block.ExpansionHubBlock.FACING, Direction.EAST));
		var hub = helper.getBlockEntity(hubPos, com.payonel.modularcomputers.block.ExpansionHubBlockEntity.class);
		hub.cards().setItem(0, new ItemStack(ModItems.REDSTONE_CARD));
		RedstoneCard card = (RedstoneCard) hub.card(0).orElseThrow();
		card.power().supply(this); // (as a running computer's bus powers it, its program taking data)
		card.accepting(true);
		card.set(args(Map.of("front", Map.of("powered", 6L), "left", Map.of("powered", 2L))));
		helper.succeedWhen(() -> {
			helper.assertValueEqual(field(card, "front", "powered"), 6L, "answered as it's named");
			helper.assertValueEqual(hub.redstoneOut(Direction.WEST), 6, "its front: east, the way the hub faces");
			helper.assertValueEqual(hub.redstoneOut(Direction.SOUTH), 2, "its own left, facing east: north");
			helper.assertValueEqual(hub.redstoneOut(Direction.EAST), 0, "nothing behind it");
		});
	}

	/**
	 * Minecraft writes only chunks marked changed, even at an unload: a device's data changing (keys
	 * typed or read, events, outputs) marks its block's chunk at once, or the old copy stays on disk.
	 */
	@GameTest
	public void aDevicesDataChangingMarksItsChunkForTheNextSave(GameTestHelper helper) {
		BlockPos screenPos = POS.east(2);
		BlockPos hubPos = POS.west(2);
		helper.setBlock(screenPos, ModBlocks.TIER3_SCREEN);
		helper.setBlock(hubPos, ModBlocks.EXPANSION_HUB);
		var screen = helper.getBlockEntity(screenPos, com.payonel.modularcomputers.block.ScreenBlockEntity.class);
		var hub = helper.getBlockEntity(hubPos, com.payonel.modularcomputers.block.ExpansionHubBlockEntity.class);
		hub.cards().setItem(0, new ItemStack(ModItems.REDSTONE_CARD));
		RedstoneCard card = (RedstoneCard) hub.card(0).orElseThrow();
		screen.terminal().accepting(true); // as on a running computer's bus
		card.accepting(true);
		var screenChunk = helper.getLevel().getChunkAt(helper.absolutePos(screenPos));
		var hubChunk = helper.getLevel().getChunkAt(helper.absolutePos(hubPos));
		java.util.Map<Runnable, net.minecraft.world.level.chunk.LevelChunk> changes = new java.util.LinkedHashMap<>();
		changes.put(() -> screen.terminal().press("a"), screenChunk);
		changes.put(() -> Queued.raw(screen.terminal(), "data"), screenChunk);
		changes.put(() -> card.set(args(Map.of("up", Map.of("powered", 3L)))), hubChunk);
		changes.put(() -> card.sense(0, 5), hubChunk);
		changes.put(() -> Queued.raw(card, "events"), hubChunk);
		changes.forEach((change, chunk) -> {
			screenChunk.tryMarkSaved();
			hubChunk.tryMarkSaved();
			helper.assertTrue(!chunk.isUnsaved(), "saved");
			change.run();
			helper.assertTrue(chunk.isUnsaved(), "marked at once, for the next save");
		});
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void aWeatherCardReportsTheWeatherAndItsChanges(GameTestHelper helper) {
		WeatherCard card = computerWith(helper, ModItems.WEATHER_SENSOR_CARD, WeatherCard.class);
		// The test world's biome never rains (as a desert): it reports clear there, rain or not.
		helper.startSequence()
			.thenIdle(21)
			.thenExecute(() -> {
				helper.assertValueEqual(card.getWeather(args()).first(), "clear", "clear here");
				var none = net.minecraft.world.level.biome.Biome.Precipitation.NONE;
				var rain = net.minecraft.world.level.biome.Biome.Precipitation.RAIN;
				var snow = net.minecraft.world.level.biome.Biome.Precipitation.SNOW;
				helper.assertValueEqual(List.of(com.payonel.modularcomputers.block.CardWorld.weather(false, false, rain),
					com.payonel.modularcomputers.block.CardWorld.weather(true, false, rain), com.payonel.modularcomputers.block.CardWorld.weather(true, true, rain),
					com.payonel.modularcomputers.block.CardWorld.weather(true, false, snow), com.payonel.modularcomputers.block.CardWorld.weather(true, true, none)),
					List.of("clear", "rain", "thunder", "snow", "clear"), "the weather by biome");
				card.sense("rain"); // as the world would, where it rains
				Map<?, ?> event = (Map<?, ?>) Queued.next(card);
				helper.assertTrue(event != null && "clear".equals(event.get("old")) && "rain".equals(event.get("new")), "a change is an event: " + event);
				helper.assertValueEqual(card.getWeather(args()).first(), "rain", "and what it reports");
			})
			.thenSucceed();
	}

	/** A GPS card says where its computer's block is in the world and the way it faces, as the game's debug screen does, however it's turned. */
	@GameTest
	public void aGpsCardSaysWhereItsComputerIsAndTheWayItFaces(GameTestHelper helper) {
		var card = computerWith(helper, ModItems.GPS_CARD, com.payonel.modularcomputers.device.GpsCard.class);
		Map.of(Direction.SOUTH, 0L, Direction.WEST, 90L, Direction.NORTH, 180L, Direction.EAST, -90L).forEach((front, heading) -> {
			helper.getLevel().setBlockAndUpdate(helper.absolutePos(POS), helper.getBlockState(POS).setValue(CaseBlock.FACING, front));
			same(helper, card.get(args()).first(), place(helper.absolutePos(POS), heading), "facing " + front);
		});
		BlockPos hubPos = POS.west(2);
		helper.setBlock(hubPos, ModBlocks.EXPANSION_HUB.defaultBlockState().setValue(com.payonel.modularcomputers.block.ExpansionHubBlock.FACING, Direction.EAST));
		var hub = helper.getBlockEntity(hubPos, com.payonel.modularcomputers.block.ExpansionHubBlockEntity.class);
		hub.cards().setItem(0, new ItemStack(ModItems.GPS_CARD));
		same(helper, ((com.payonel.modularcomputers.device.GpsCard) hub.card(0).orElseThrow()).get(args()).first(), place(helper.absolutePos(hubPos), -90), "in a hub, the hub's");
		helper.succeed();
	}

	private static Map<String, Object> place(BlockPos at, long heading) {
		return Map.of("x", (long) at.getX(), "y", (long) at.getY(), "z", (long) at.getZ(), "heading", heading);
	}

	/** A robot told its position by its GPS card (the user's: its heading too) is where the card says it is, wherever it walks and turns. */
	@GameTest(maxTicks = 200)
	public void aRobotToldByItsGpsCardStaysWhereTheCardSays(GameTestHelper helper) {
		var golem = GolemFlightGameTest.golem(helper, false); // (facing east)
		golem.board().parts().setItem(CaseMenu.EXP_SLOTS + 1, new ItemStack(ModItems.GPS_CARD));
		List<Object> events = new ArrayList<>();
		helper.onEachTick(() -> {
			Object event;
			while ((event = Queued.next(golem.robotics())) != null) {
				events.add(event);
			}
		});
		var card = new com.payonel.modularcomputers.device.GpsCard[1];
		List<Map<?, ?>> said = new ArrayList<>();
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				card[0] = golem.board().cards().stream().filter(com.payonel.modularcomputers.device.GpsCard.class::isInstance)
					.map(com.payonel.modularcomputers.device.GpsCard.class::cast).findFirst().orElseThrow();
				Map<?, ?> at = (Map<?, ?>) card[0].get(args()).first();
				same(helper, at, place(golem.blockPosition(), -90), "where it is, facing east");
				helper.assertTrue(!golem.robotics().setPosition(args(at.get("x"), at.get("y"), at.get("z"), at.get("heading"))).failed(), "told");
				golem.robotics().walk(args(3L, 1L));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(events.size(), 1, "walked"))
			.thenExecute(() -> {
				same(helper, golem.robotics().position(args()).first(), card[0].get(args()).first(), "its position after a walk");
				golem.robotics().turnTo(args(180L));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(events.size(), 2, "turned"))
			.thenExecute(() -> {
				same(helper, golem.robotics().position(args()).first(), card[0].get(args()).first(), "and after a turn");
				same(helper, card[0].get(args()).first(), place(golem.blockPosition(), 180), "facing north");
			})
			.thenWaitUntil(() -> { // (its walk and its turn were news, the last all that waits)
				if (Queued.next(card[0]) instanceof Map<?, ?> event) {
					said.add(event);
				}
				helper.assertTrue(!said.isEmpty(), "its card said it moved");
			})
			.thenExecute(() -> {
				Map<String, Object> last = new java.util.LinkedHashMap<>(place(golem.blockPosition(), 180));
				last.put("event", "change");
				helper.assertTrue(said.size() == 1 && said.getFirst().entrySet().containsAll(last.entrySet()), "where it is now: " + said);
				helper.assertTrue(said.getFirst().get("lost") instanceof Long lost && lost > 0, "the ones before it counted: " + said);
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 60)
	public void aMotionSensorSeesMobsMoveWhereInItsComputersFrameAndNotItems(GameTestHelper helper) {
		MotionSensorCard card = computerWith(helper, ModItems.MOTION_SENSOR_CARD, MotionSensorCard.class);
		ItemEntity drop = new ItemEntity(helper.getLevel(), helper.absolutePos(POS.east(2)).getX() + 0.5, helper.absolutePos(POS).getY() + 0.5,
			helper.absolutePos(POS).getZ() + 0.5, new ItemStack(Items.DIAMOND));
		drop.setDeltaMovement(0, 0, 0);
		drop.setNoGravity(true);
		helper.getLevel().addFreshEntity(drop);
		var pig = helper.spawn(EntityTypes.PIG, POS.north(3));
		pig.setNoAi(true);
		List<Map<?, ?>> seen = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> {
				Object event;
				while ((event = Queued.next(card)) != null) {
					seen.add((Map<?, ?>) event);
				}
				helper.assertTrue(!seen.isEmpty(), "saw something");
			})
			.thenExecute(() -> {
				helper.assertTrue(seen.stream().allMatch(e -> "minecraft:pig".equals(e.get("name"))), "mobs only: " + seen);
				Map<?, ?> first = seen.getFirst();
				helper.assertValueEqual(first.keySet(), java.util.Set.of("event", "name", "at"), "which mob, and where");
				same(helper, ((Map<?, ?>) first.get("at")).get("forward"), -3.0, "three blocks north of it: behind (its front is south)");
				same(helper, ((Map<?, ?>) first.get("at")).get("right"), 0.0, "straight behind");
			})
			.thenSucceed();
	}

	/** It sees what's in sight: not through a wall, but through glass; what comes into view is news, moved or not; and nothing invisible. */
	@GameTest(maxTicks = 200)
	public void aMotionSensorSeesNeitherThroughWallsNorTheInvisible(GameTestHelper helper) {
		MotionSensorCard card = computerWith(helper, ModItems.MOTION_SENSOR_CARD, MotionSensorCard.class);
		BlockPos wall = POS.north(2);
		for (BlockPos block : List.of(wall, wall.above())) {
			helper.setBlock(block, Blocks.STONE);
		}
		var pig = helper.spawn(EntityTypes.PIG, POS.north(3));
		pig.setNoAi(true);
		List<Map<?, ?>> seen = new ArrayList<>();
		helper.onEachTick(() -> {
			Object event;
			while ((event = Queued.next(card)) != null) {
				seen.add((Map<?, ?>) event);
			}
		});
		Runnable step = () -> pig.teleportTo(pig.getX(), pig.getY(), pig.getZ() - 0.25);
		helper.startSequence()
			.thenIdle(15)
			.thenExecute(step)
			.thenIdle(15)
			.thenExecute(() -> {
				helper.assertTrue(seen.isEmpty(), "nothing through the wall: " + seen);
				helper.setBlock(wall, Blocks.GLASS);
				helper.setBlock(wall.above(), Blocks.GLASS);
			})
			.thenWaitUntil(() -> helper.assertTrue(!seen.isEmpty(), "in view through glass"))
			.thenExecute(() -> {
				pig.setInvisible(true);
				seen.clear();
			})
			.thenIdle(15)
			.thenExecute(step)
			.thenIdle(15)
			.thenExecute(() -> {
				helper.assertTrue(seen.isEmpty(), "nothing invisible: " + seen);
				pig.setInvisible(false);
			})
			.thenWaitUntil(() -> helper.assertTrue(!seen.isEmpty(), "in view again"))
			.thenSucceed();
	}

	/** A robot's sensor says where in its own frame (its heading, its own right), so as it turns, what it sees turns with it. */
	@GameTest(maxTicks = 120)
	public void aGolemsMotionSensorSaysWhereInItsOwnFrameAsItTurns(GameTestHelper helper) {
		var golem = GolemFlightGameTest.golem(helper, false); // (facing east)
		golem.board().parts().setItem(CaseMenu.EXP_SLOTS + 1, new ItemStack(ModItems.MOTION_SENSOR_CARD));
		BlockPos at = golem.blockPosition().subtract(helper.absolutePos(BlockPos.ZERO));
		var pig = helper.spawn(EntityTypes.PIG, at.east(3));
		pig.setNoAi(true);
		List<Map<?, ?>> seen = new ArrayList<>();
		helper.onEachTick(() -> {
			if (!golem.machine().isPowered()) {
				return;
			}
			golem.board().cards().stream().filter(MotionSensorCard.class::isInstance).map(MotionSensorCard.class::cast).findFirst().ifPresent(card -> {
				Object event;
				while ((event = Queued.next(card)) != null) {
					seen.add((Map<?, ?>) event);
				}
			});
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(!seen.isEmpty(), "saw it"))
			.thenExecute(() -> {
				same(helper, ((Map<?, ?>) seen.getLast().get("at")).get("forward"), 3.0, "three blocks ahead (east, its heading)");
				same(helper, ((Map<?, ?>) seen.getLast().get("at")).get("right"), 0.0, "straight ahead");
				helper.assertTrue(!golem.robotics().turn(args("left")).failed(), "it turns left: north");
			})
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(net.minecraft.util.Mth.wrapDegrees(golem.getYRot() - 180)) < 1, "facing north: " + golem.getYRot()))
			.thenExecute(() -> {
				seen.clear();
				pig.teleportTo(pig.getX() + 0.5, pig.getY(), pig.getZ()); // (it moves: half a block further east)
			})
			.thenWaitUntil(() -> helper.assertTrue(!seen.isEmpty(), "saw it move"))
			.thenExecute(() -> {
				same(helper, ((Map<?, ?>) seen.getLast().get("at")).get("forward"), 0.0, "beside it now");
				same(helper, ((Map<?, ?>) seen.getLast().get("at")).get("right"), 3.5, "on its own right (east, facing north)");
			})
			.thenSucceed();
	}

	/**
	 * What the world answers a set with (dust beside the card, powered by it) is the set's: its end
	 * says each face as it is then, and no face's news follows for it.
	 */
	@GameTest(maxTicks = 100)
	public void whatTheWorldAnswersASetWithIsTheSets(GameTestHelper helper) {
		RedstoneCard card = computerWith(helper, ModItems.REDSTONE_CARD, RedstoneCard.class);
		helper.setBlock(POS.north().below(), Blocks.STONE);
		helper.setBlock(POS.north(), Blocks.REDSTONE_WIRE);
		List<Map<?, ?>> events = new ArrayList<>();
		helper.onEachTick(() -> {
			Object event;
			while ((event = Queued.next(card)) != null) {
				events.add((Map<?, ?>) event);
			}
		});
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> card.set(args(Map.of("back", Map.of("powered", 15L)))))
			.thenWaitUntil(() -> helper.assertTrue(events.stream().anyMatch(e -> "set".equals(e.get("event"))), "on: " + events))
			.thenIdle(3)
			.thenExecute(() -> {
				events.clear();
				card.set(args(Map.of("back", Map.of("powered", 0L))));
			})
			.thenWaitUntil(() -> helper.assertTrue(events.stream().anyMatch(e -> "set".equals(e.get("event"))), "off: " + events))
			.thenIdle(3)
			.thenExecute(() -> {
				Map<?, ?> end = events.stream().filter(e -> "set".equals(e.get("event"))).findFirst().orElseThrow();
				Map<?, ?> back = (Map<?, ?>) ((Map<?, ?>) end.get("result")).get("back");
				same(helper, back.get("level"), 0L, "its end says the face as it is then: the dust's dark too");
				helper.assertTrue(events.stream().noneMatch(e -> "back".equals(e.get("face"))), "no news for its own change: " + events);
			})
			.thenSucceed();
	}

	/** A golem's motion sensor sees what moves round it, never the golem itself, however it walks. */
	@GameTest(maxTicks = 120)
	public void aGolemsMotionSensorDoesntSeeItsGolem(GameTestHelper helper) {
		var golem = GolemFlightGameTest.golem(helper, false);
		golem.board().parts().setItem(CaseMenu.EXP_SLOTS + 1, new ItemStack(ModItems.MOTION_SENSOR_CARD));
		String itself = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(golem.getType()).toString();
		List<Map<?, ?>> seen = new ArrayList<>();
		boolean[] walked = {false};
		helper.onEachTick(() -> golem.board().cards().stream().filter(MotionSensorCard.class::isInstance).map(MotionSensorCard.class::cast).findFirst()
			.ifPresent(card -> {
				Object event;
				while ((event = Queued.next(card)) != null) {
					seen.add((Map<?, ?>) event);
				}
			}));
		helper.startSequence()
			.thenExecuteAfter(5, () -> walked[0] = !golem.robotics().walk(args(2L)).failed())
			.thenWaitUntil(() -> helper.assertTrue(walked[0] && !golem.robotics().busy(), "walked"))
			.thenExecuteAfter(10, () -> helper.assertTrue(seen.stream().noneMatch(e -> itself.equals(e.get("name"))), "never itself: " + seen))
			.thenSucceed();
	}

	@GameTest(maxTicks = 60)
	public void anAudioSensorHearsSoundsAndLevelEventsByIdWhereInItsComputersFrameWithinTheirRange(GameTestHelper helper) {
		var card = computerWith(helper, ModItems.AUDIO_SENSOR_CARD, com.payonel.modularcomputers.device.AudioSensorCard.class);
		BlockPos near = helper.absolutePos(POS.north(3));
		BlockPos far = helper.absolutePos(POS.north(40)); // past a sound's range at its usual volume (16 blocks)
		List<Map<?, ?>> heard = new ArrayList<>();
		helper.startSequence()
			.thenIdle(2) // (powered: its computer runs)
			.thenExecute(() -> {
				helper.getLevel().playSound(null, far.getX() + 0.5, far.getY() + 0.5, far.getZ() + 0.5,
					net.minecraft.sounds.SoundEvents.PIGLIN_ANGRY, net.minecraft.sounds.SoundSource.HOSTILE, 1, 1);
				helper.getLevel().playSound(null, near.getX() + 0.5, near.getY() + 0.5, near.getZ() + 0.5,
					net.minecraft.sounds.SoundEvents.PIGLIN_AMBIENT, net.minecraft.sounds.SoundSource.HOSTILE, 1, 1);
				helper.getLevel().levelEvent(net.minecraft.world.level.block.LevelEvent.SOUND_DISPENSER_DISPENSE, near, 0);
			})
			.thenWaitUntil(() -> {
				Object event;
				while ((event = Queued.next(card)) != null) {
					// (only what this test played, north of it: tests run side by side, and it hears its neighbours' too)
					if (((Map<?, ?>) ((Map<?, ?>) event).get("at")).get("right") instanceof Number right && right.doubleValue() == 0) {
						heard.add((Map<?, ?>) event);
					}
				}
				helper.assertValueEqual(heard.size(), 2, "the two near sounds: " + heard);
			})
			.thenExecute(() -> {
				helper.assertValueEqual(heard.getFirst().get("name"), "minecraft:entity.piglin.ambient", "the sound the game played, by its id");
				helper.assertValueEqual(heard.getFirst().keySet(), java.util.Set.of("event", "name", "at"), "and where: nothing else");
				same(helper, ((Map<?, ?>) heard.getFirst().get("at")).get("forward"), -3.0, "three blocks north of it: behind (its front is south)");
				helper.assertValueEqual(heard.get(1).get("name"), "minecraft:block.dispenser.dispense", "a level event's sound");
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void aSoundCardPlaysWhatsWrittenByGameTimeAndAnAudioSensorHearsItStart(GameTestHelper helper) {
		var card = computerWith(helper, ModItems.SOUND_CARD, com.payonel.modularcomputers.device.SoundCard.class);
		CaseBlockEntity computer = helper.getBlockEntity(POS, CaseBlockEntity.class);
		computer.parts().setItem(CaseMenu.EXP_SLOTS + 2, new ItemStack(ModItems.AUDIO_SENSOR_CARD));
		List<Map<?, ?>> heard = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(computer.machine().board().bus().devices().stream()
				.anyMatch(com.payonel.modularcomputers.device.AudioSensorCard.class::isInstance), "the sensor on the bus"))
			.thenIdle(2) // (powered: its computer runs)
			.thenExecute(() -> {
				card.setVolume(args(0L));
				card.write(args("x".repeat(4000)));
			})
			.thenIdle(3)
			.thenExecute(() -> {
				var sensor = computer.machine().board().bus().devices().stream()
					.filter(com.payonel.modularcomputers.device.AudioSensorCard.class::isInstance).findFirst().orElseThrow();
				for (Object event; (event = Queued.next(sensor)) != null; ) {
					helper.assertTrue(!"modularcomputers:sound_card".equals(((Map<?, ?>) event).get("name")) || !Map.of("forward", 0.0, "right", 0.0, "up", 0.0)
						.equals(((Map<?, ?>) event).get("at")), "silent, it isn't heard: " + event);
				}
				card.reset(args());
				card.setVolume(args(100L));
			})
			.thenExecute(() -> helper.assertValueEqual(card.write(args("x".repeat(4000))).first(), 4000L, "half a second at 8000 a second"))
			.thenWaitUntil(() -> {
				var sensor = computer.machine().board().bus().devices().stream()
					.filter(com.payonel.modularcomputers.device.AudioSensorCard.class::isInstance).findFirst().orElseThrow();
				Object event;
				while ((event = Queued.next(sensor)) != null) {
					heard.add((Map<?, ?>) event);
				}
				helper.assertValueEqual(card.getDelay(args()).first(), 0L, "played out, by game time");
			})
			.thenExecute(() -> helper.assertTrue(heard.stream().anyMatch(event -> "modularcomputers:sound_card".equals(event.get("name"))),
				"the sensor heard it start: " + heard))
			.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void aBelRingsTheTerminalsBellOnceForBellsCloseTogether(GameTestHelper helper) {
		var sensor = computerWith(helper, ModItems.AUDIO_SENSOR_CARD, com.payonel.modularcomputers.device.AudioSensorCard.class);
		CaseBlockEntity computer = helper.getBlockEntity(POS, CaseBlockEntity.class);
		TestPrograms.withScreen(computer); // (its terminal: a screen in its gold slot)
		List<Map<?, ?>> heard = new ArrayList<>();
		helper.startSequence()
			.thenIdle(BELL_GAP_TICKS) // (the sensor powered and listening)
			.thenExecute(() -> computer.terminal().write("\u0007\u0007\u0007")) // (as a program's write comes)
			.thenIdle(BELL_GAP_TICKS)
			.thenExecute(() -> computer.terminal().write("\u0007"))
			.thenWaitUntil(() -> {
				Object event;
				while ((event = Queued.next(sensor)) != null) {
					heard.add((Map<?, ?>) event);
				}
				helper.assertValueEqual(heard.stream().filter(sound -> "modularcomputers:bell".equals(sound.get("name"))).count(), 2L,
					"\\a\\a\\a rings once, a \\a later again: " + heard);
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 60)
	public void anOperatorCardRunsServerCommandsAsACommandBlockDoes(GameTestHelper helper) {
		var card = computerWith(helper, ModItems.OPERATOR_CARD, com.payonel.modularcomputers.device.OperatorCard.class);
		Map<?, ?> answer = (Map<?, ?>) card.command(args("time set 1000")).first();
		helper.assertValueEqual(answer.get("successes"), 1L, "it ran, once: " + answer);
		helper.assertValueEqual(helper.getLevel().getOverworldClockTime() % 24000, 1000L, "the world's time is set");
		helper.assertTrue(String.valueOf(answer.get("message")).contains("1000"), "and it said so: " + answer);
		helper.assertValueEqual(answer.get("key"), "commands.time.set.absolute", "its message's own key, as the game gave it");
		helper.assertValueEqual(answer.keySet(), java.util.Set.of("successes", "result", "message", "key"), "what the game gave, nothing more");
		Map<?, ?> refused = (Map<?, ?>) card.command(args("op somebody")).first();
		helper.assertValueEqual(refused.get("successes"), 0L, "an operator's own command is past a command block's permission");
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void aBluetoothCardsLinkIsReadAndSetOnTheCardItself(GameTestHelper helper) {
		var card = computerWith(helper, ModItems.BLUETOOTH_CARD, com.payonel.modularcomputers.device.BluetoothCard.class);
		CaseBlockEntity computer = helper.getBlockEntity(POS, CaseBlockEntity.class);
		java.util.UUID other = java.util.UUID.randomUUID();
		helper.assertTrue(card.getLink(args()).first() == null, "linked to nothing");
		helper.assertValueEqual(card.getBoard(args()).first(), computer.boardId().toString(), "its computer's board");
		helper.assertTrue(!card.setLink(args(other.toString())).failed(), "relinked");
		helper.assertValueEqual(computer.parts().getItem(CaseMenu.EXP_SLOTS + 1).get(com.payonel.modularcomputers.item.ModComponents.BLUETOOTH_LINK), other,
			"on the card itself");
		helper.assertValueEqual(card.getLink(args()).first(), other.toString(), "read back");
		helper.assertTrue(card.setLink(args("not an id")).failed(), "not an id");
		helper.assertTrue(!card.setLink(args()).failed(), "unlinked");
		helper.assertTrue(!computer.parts().getItem(CaseMenu.EXP_SLOTS + 1).has(com.payonel.modularcomputers.item.ModComponents.BLUETOOTH_LINK), "gone from it");
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void aMotionSensorSeesAPlayerMove(GameTestHelper helper) {
		MotionSensorCard card = computerWith(helper, ModItems.MOTION_SENSOR_CARD, MotionSensorCard.class);
		var player = GameTests.serverPlayer(helper);
		BlockPos at = helper.absolutePos(POS.north(3));
		player.teleportTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
		List<Map<?, ?>> seen = new ArrayList<>();
		helper.startSequence()
			.thenIdle(10)
			.thenExecute(() -> player.teleportTo(player.getX() + 1, player.getY(), player.getZ()))
			.thenWaitUntil(() -> {
				Object event;
				while ((event = Queued.next(card)) != null) {
					seen.add((Map<?, ?>) event);
				}
				helper.assertTrue(seen.stream().anyMatch(e -> "minecraft:player".equals(e.get("name"))), "saw the player: " + seen);
			})
			.thenSucceed();
	}

	/**
	 * The whole way, in a world: mcos on a case with the least RAM (no cache: every read a call), a
	 * motion sensor card put in while it runs, a pig, and a program reading the card's file.
	 */
	/** How often the pig steps on while evtest watches, in ticks. */
	private static final int MOVE_EVERY = 5;

	@GameTest(maxTicks = 3000) // (mcos boots off the disk, a board call a read: a loaded host's ticks are many)
	public void mcosReadsAMotionSensorPutInWhileItRunsAsAMobMoves(GameTestHelper helper) {
		helper.setBlock(POS, ModBlocks.TIER3_CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.SOUTH));
		CaseBlockEntity computer = helper.getBlockEntity(POS, CaseBlockEntity.class);
		TestPrograms.withScreen(computer);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER1_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER1_RAM));
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, new ItemStack(ModItems.EEPROM));
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		computer.parts().setItem(CaseMenu.SATA_SLOTS, new ItemStack(ModItems.TIER1_HARD_DISK));
		java.util.UUID disk = computer.parts().getItem(CaseMenu.SATA_SLOTS).get(com.payonel.modularcomputers.item.ModComponents.SERIAL);
		java.nio.file.Path seen = CaseBlockEntity.diskFolder(helper.getLevel().getServer(), disk).resolve("seen");
		computer.pressPower();
		// A pig that stays where it's put (no AI: one left to wander through the boot reached the test's
		// barrier walls, and a step, a teleport, which has no collisions, put it in one, where it
		// suffocated, and nothing moved again), stepping between two places of its own in the test's space.
		var pig = helper.spawn(EntityTypes.PIG, POS.north(3));
		pig.setNoAi(true);
		double home = pig.getX();
		int[] ticks = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(computer.machine().runner().map(r -> r.state() == com.payonel.modularcomputers.runtime.Runner.State.WAITING)
				.orElse(false) && computer.terminal().buffer().rows().stream().anyMatch(row -> row.contains("$")), "at the shell"))
			.thenExecute(() -> computer.parts().setItem(CaseMenu.EXP_SLOTS + 1, new ItemStack(ModItems.MOTION_SENSOR_CARD))) // (put in while it runs)
			.thenIdle(10)
			.thenExecute(() -> "evtest motion0 | head -n 5 > /seen\r".chars().forEach(c -> computer.terminal().press(String.valueOf((char) c))))
			.thenWaitUntil(() -> {
				// It steps back and forth (staying in the sensor's reach), a step every few ticks, till two of
				// its motions are read (after evtest's heading): a file shows what comes after its open (evdev's
				// way), so moves before evtest opened it aren't its to read.
				if (++ticks[0] % MOVE_EVERY == 0) {
					pig.teleportTo(home + (ticks[0] / MOVE_EVERY % 2 == 0 ? 1 : 0), pig.getY(), pig.getZ());
				}
				try {
					helper.assertTrue(java.nio.file.Files.isRegularFile(seen) && java.nio.file.Files.readString(seen).lines().count() == 5,
						"two motions read; the screen: " + computer.terminal().buffer().rows());
				} catch (java.io.IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			})
			.thenSucceed();
	}
}
