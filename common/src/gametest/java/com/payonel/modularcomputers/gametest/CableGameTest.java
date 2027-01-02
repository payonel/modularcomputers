package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.block.CaseBlock;
import com.payonel.modularcomputers.block.CaseBlockEntity;
import com.payonel.modularcomputers.block.CableBlock;
import com.payonel.modularcomputers.block.ModBlocks;
import com.payonel.modularcomputers.block.ScreenBlock;
import com.payonel.modularcomputers.block.ScreenBlockEntity;
import com.payonel.modularcomputers.bus.BusStatus;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.menu.CaseMenu;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Server game tests for screens and cables: cables join each other and the sides of screens
 * and computers, and a computer finds the screens wired to it, puts them on its bus and shows
 * its console on them.
 */
public class CableGameTest {
	private static final BlockPos COMPUTER = new BlockPos(1, 1, 1);

	private static CaseBlockEntity computer(GameTestHelper helper, BlockPos pos, boolean parts) {
		helper.setBlock(pos, ModBlocks.TIER3_CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.SOUTH));
		CaseBlockEntity computer = helper.getBlockEntity(pos, CaseBlockEntity.class);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU)); // no CPU, no bus
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		TestPrograms.withScreen(computer); // its own screen, in the gold slot
		if (parts) {
			computer.parts().setItem(CaseMenu.EEPROM_SLOT, new ItemStack(ModItems.EEPROM));
			computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
			TestPrograms.flash(computer, TestPrograms.HELLO);
		}
		return computer;
	}

	private static ScreenBlockEntity screen(GameTestHelper helper, BlockPos pos, Direction facing) {
		helper.setBlock(pos, ModBlocks.TIER3_SCREEN.defaultBlockState().setValue(ScreenBlock.FACING, facing));
		return helper.getBlockEntity(pos, ScreenBlockEntity.class);
	}

	/** Places a cable the way a player would: it joins its neighbors. */
	private static void cable(GameTestHelper helper, BlockPos pos) {
		BlockPos absolute = helper.absolutePos(pos);
		helper.getLevel().setBlock(absolute, CableBlock.withConnections(helper.getLevel(), absolute, ModBlocks.CABLE.defaultBlockState()),
			Block.UPDATE_ALL);
	}

	/** Computer, two cable blocks, then a screen facing south. */
	private static ScreenBlockEntity wiredScreen(GameTestHelper helper) {
		cable(helper, new BlockPos(2, 1, 1));
		cable(helper, new BlockPos(3, 1, 1));
		return screen(helper, new BlockPos(4, 1, 1), Direction.SOUTH);
	}

	private static Optional<com.payonel.modularcomputers.board.BoardAssembly.BusEntry> entryFor(CaseBlockEntity computer, ScreenBlockEntity screen) {
		return computer.busEntries().stream().filter(entry -> entry.key().equals("id:" + screen.id())).findFirst();
	}

	private static boolean onBus(CaseBlockEntity computer, ScreenBlockEntity screen) {
		return computer.machine().board().bus().devices().contains(screen.terminal());
	}

	private static boolean showsText(Terminal display) {
		return display.buffer().row(0).contains("hello");
	}

	@GameTest
	public void cablesJoinCablesAndTheSidesOfScreensAndComputers(GameTestHelper helper) {
		computer(helper, COMPUTER, false);
		cable(helper, new BlockPos(2, 1, 1));
		helper.assertBlockProperty(new BlockPos(2, 1, 1), PipeBlock.WEST, true);
		cable(helper, new BlockPos(1, 1, 2)); // in front of the computer: the keyboard, no port
		helper.assertBlockProperty(new BlockPos(1, 1, 2), PipeBlock.NORTH, false);
		cable(helper, new BlockPos(3, 1, 1));
		helper.assertBlockProperty(new BlockPos(2, 1, 1), PipeBlock.EAST, true);
		helper.assertBlockProperty(new BlockPos(3, 1, 1), PipeBlock.WEST, true);
		screen(helper, new BlockPos(4, 1, 1), Direction.WEST); // its glass faces the cable
		helper.assertBlockProperty(new BlockPos(3, 1, 1), PipeBlock.EAST, false);
		screen(helper, new BlockPos(4, 1, 1), Direction.SOUTH);
		helper.assertBlockProperty(new BlockPos(3, 1, 1), PipeBlock.EAST, true);
		helper.setBlock(new BlockPos(4, 1, 1), net.minecraft.world.level.block.Blocks.AIR);
		helper.assertBlockProperty(new BlockPos(3, 1, 1), PipeBlock.EAST, false);
		helper.succeed();
	}

	@GameTest
	public void aComputerListsTheScreensWiredToItAndShowsHelloWorldOnThem(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		ScreenBlockEntity screen = wiredScreen(helper);
		helper.succeedWhen(() -> {
			var entry = entryFor(computer, screen).orElseThrow(() -> helper.assertionException("the screen should be in the bus order"));
			helper.assertValueEqual(entry.name().getString(), "Tier 3 Screen", "cabled device name");
			helper.assertValueEqual(entry.location().getString(), "cable, 3m", "cabled device location");
			helper.assertValueEqual(entry.device(), Optional.of(helper.absolutePos(new BlockPos(4, 1, 1))), "where the bulb points");
			helper.assertTrue(entry.connected(), "new cabled devices start connected");
			helper.assertTrue(onBus(computer, screen), "the screen should be on the machine's bus");
			if (!computer.machine().isPowered()) {
				computer.pressPower();
			}
			helper.assertTrue(showsText(computer.terminal()), "the built-in display shows hello world");
			helper.assertTrue(showsText(screen.terminal()), "so does the wired screen");
		});
	}

	@GameTest
	public void aScreenWiredToARunningComputerShowsTheConsole(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		computer.pressPower();
		ScreenBlockEntity screen = wiredScreen(helper);
		helper.succeedWhen(() -> helper.assertTrue(showsText(screen.terminal()), "a screen plugged into a running computer shows its console"));
	}

	@GameTest(maxTicks = 60)
	public void breakingTheComputerLeavesItsScreensDark(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		computer.pressPower();
		ScreenBlockEntity screen = wiredScreen(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(showsText(screen.terminal()), "lit by the running computer"))
			.thenExecute(() -> helper.destroyBlock(COMPUTER))
			.thenExecute(() -> {
				helper.assertTrue(screen.terminal().buffer().isBlank(), "bus-powered: no computer, no power, dark");
				helper.assertTrue(!screen.terminal().power().powered(), "nothing supplies it");
			})
			.thenSucceed();
	}

	@GameTest
	public void disconnectingAScreenTakesItOffTheBusAndBlanksIt(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		computer.pressPower();
		ScreenBlockEntity screen = wiredScreen(helper);
		String key = "id:" + screen.id();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(showsText(screen.terminal()), "connected first"))
			.thenExecute(() -> {
				helper.assertTrue(computer.setConnected(key, false), "the plug comes out");
				helper.assertTrue(!onBus(computer, screen), "a disconnected screen is off the bus");
				helper.assertTrue(screen.terminal().buffer().isBlank(), "and goes blank");
				var entry = entryFor(computer, screen).orElseThrow(() -> helper.assertionException("still listed"));
				helper.assertTrue(!entry.connected(), "listed as disconnected");
				helper.assertTrue(!computer.setConnected(computer.busEntries().get(0).key(), false), "built-ins can't be unplugged");
				helper.assertTrue(computer.setConnected(key, true), "plugged back in");
				helper.assertTrue(showsText(screen.terminal()), "shows the console again");
			})
			.thenSucceed();
	}

	@GameTest
	public void aScreenThatGoesAwayStaysListedOfflineInItsPlaceUntilForgotten(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, false);
		ScreenBlockEntity screen = wiredScreen(helper);
		String key = "id:" + screen.id();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(entryFor(computer, screen).filter(com.payonel.modularcomputers.board.BoardAssembly.BusEntry::online).isPresent(), "found"))
			.thenExecute(() -> {
				helper.assertTrue(!computer.forgetDevice(key), "an online device can't be forgotten");
				helper.destroyBlock(new BlockPos(3, 1, 1)); // cut the cable
			})
			.thenWaitUntil(() -> helper.assertTrue(entryFor(computer, screen).filter(entry -> !entry.online()).isPresent(), "offline, still listed"))
			.thenExecute(() -> {
				helper.assertValueEqual(entryFor(computer, screen).get().location().getString(), "offline", "its row says so");
				helper.assertTrue(!onBus(computer, screen), "not on the bus");
				cable(helper, new BlockPos(3, 1, 1));
			})
			.thenWaitUntil(() -> helper.assertTrue(entryFor(computer, screen).filter(com.payonel.modularcomputers.board.BoardAssembly.BusEntry::online).isPresent(), "back online"))
			.thenExecute(() -> helper.destroyBlock(new BlockPos(3, 1, 1)))
			.thenWaitUntil(() -> helper.assertTrue(entryFor(computer, screen).filter(entry -> !entry.online()).isPresent(), "offline again"))
			.thenExecute(() -> {
				helper.assertTrue(computer.forgetDevice(key), "forgotten");
				helper.assertTrue(entryFor(computer, screen).isEmpty(), "no longer listed");
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void aFullBusMakesNewDevicesWaitAndSaysSo(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, false);
		computer.machine().board().overrideBusCapacity(2); // its built-in terminal, and room for one external device
		ScreenBlockEntity first = wiredScreen(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(onBus(computer, first), "the first screen joins"))
			.thenExecute(() -> screen(helper, COMPUTER.above(), Direction.SOUTH)) // on top of the computer: its own way in
			.thenWaitUntil(() -> helper.assertTrue(computer.busStatus().overflow(), "the bus overflows"))
			.thenExecute(() -> {
				BusStatus status = computer.machine().board().bus().status();
				helper.assertValueEqual(status, new BusStatus(2, 2, 1, 0, 1, 1), "the bus reports it to programs too");
				helper.destroyBlock(new BlockPos(3, 1, 1)); // cut the cable: the first screen goes missing
			})
			.thenWaitUntil(() -> helper.assertTrue(!computer.busStatus().overflow(), "no longer full"))
			.thenExecute(() -> {
				helper.assertTrue(!onBus(computer, first), "the first screen is gone");
				helper.assertTrue(entryFor(computer, first).isEmpty(), "and, missing, it made room");
			})
			.thenSucceed();
	}

		@GameTest(maxTicks = 200)
	public void aScreenWiredToTwoComputersIsOnOneBusAtATime(GameTestHelper helper) {
		// A device is on one bus (user, 2026-10-13): the first board to have it holds it, the other finds it missing.
		CaseBlockEntity first = computer(helper, COMPUTER, true);
		cable(helper, new BlockPos(2, 1, 1));
		ScreenBlockEntity screen = screen(helper, new BlockPos(3, 1, 1), Direction.SOUTH);
		cable(helper, new BlockPos(4, 1, 1));
		CaseBlockEntity second = computer(helper, new BlockPos(5, 1, 1), false);
		CaseBlockEntity[] holder = new CaseBlockEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(onBus(first, screen) != onBus(second, screen), "exactly one computer has the screen");
				holder[0] = onBus(first, screen) ? first : second;
				CaseBlockEntity other = holder[0] == first ? second : first;
				helper.assertTrue(entryFor(other, screen).isEmpty(), "the other never had it: not on its bus, not listed");
			})
			.thenExecute(() -> helper.setBlock(holder[0] == first ? COMPUTER : new BlockPos(5, 1, 1), net.minecraft.world.level.block.Blocks.AIR))
			.thenWaitUntil(() -> helper.assertTrue(onBus(holder[0] == first ? second : first, screen), "its holder gone, the other takes it"))
			.thenExecute(() -> {
				CaseBlockEntity taker = holder[0] == first ? second : first;
				holder[0] = taker == first ? second : first;
				helper.setBlock(holder[0] == first ? COMPUTER : new BlockPos(5, 1, 1), ModBlocks.TIER3_CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.SOUTH));
				CaseBlockEntity again = helper.getBlockEntity(holder[0] == first ? COMPUTER : new BlockPos(5, 1, 1), CaseBlockEntity.class);
				again.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
				again.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
				holder[0] = again;
			})
			.thenIdle(25)
			.thenExecute(() -> helper.assertTrue(!onBus(holder[0], screen), "a computer placed again doesn't take it from the one that has it"))
			.thenSucceed();
	}

	@GameTest
	public void screensPassTheConnectionOnLikeACable(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		ScreenBlockEntity near = screen(helper, new BlockPos(2, 1, 1), Direction.SOUTH); // against the computer's side
		ScreenBlockEntity next = screen(helper, new BlockPos(3, 1, 1), Direction.SOUTH);
		cable(helper, new BlockPos(4, 1, 1));
		ScreenBlockEntity far = screen(helper, new BlockPos(5, 1, 1), Direction.SOUTH);
		helper.assertBlockProperty(new BlockPos(4, 1, 1), PipeBlock.WEST, true);
		helper.succeedWhen(() -> {
			for (ScreenBlockEntity screen : List.of(near, next, far)) {
				helper.assertTrue(onBus(computer, screen), "every screen in the row is on the bus");
			}
			helper.assertValueEqual(entryFor(computer, near).orElseThrow().location().getString(), "cable, 1m", "right against the computer");
			helper.assertValueEqual(entryFor(computer, next).orElseThrow().location().getString(), "cable, 2m", "one screen between");
			helper.assertValueEqual(entryFor(computer, far).orElseThrow().location().getString(), "cable, 4m", "two screens and a cable");
			if (!computer.machine().isPowered()) {
				computer.pressPower();
			}
			helper.assertTrue(showsText(far.terminal()), "the console reaches the end of the row");
		});
	}

	@GameTest(maxTicks = 100)
	public void aDisconnectedScreenStillPassesTheConnectionOn(GameTestHelper helper) {
		// Disconnecting is one computer's choice; the screen is still physically there for others.
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		ScreenBlockEntity near = screen(helper, new BlockPos(2, 1, 1), Direction.SOUTH);
		ScreenBlockEntity far = screen(helper, new BlockPos(3, 1, 1), Direction.SOUTH);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(onBus(computer, far), "found through the near screen"))
			.thenExecute(() -> computer.setConnected("id:" + near.id(), false))
			.thenIdle(25) // a scan
			.thenExecute(() -> {
				helper.assertTrue(!onBus(computer, near), "the near screen is unplugged");
				helper.assertTrue(onBus(computer, far), "but still carries the connection to the far one");
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void aScreensGlassDoesNotConnect(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, false);
		ScreenBlockEntity facing = screen(helper, new BlockPos(2, 1, 1), Direction.WEST); // glass against the computer
		helper.startSequence()
			.thenIdle(45) // a couple of scans
			.thenExecute(() -> helper.assertTrue(entryFor(computer, facing).isEmpty(), "a screen's glass has no port"))
			.thenSucceed();
	}

	@GameTest
	public void cabledDevicesAndDisconnectionsSurviveSaveAndLoad(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		ScreenBlockEntity screen = wiredScreen(helper);
		String key = "id:" + screen.id();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(entryFor(computer, screen).isPresent(), "found"))
			.thenExecute(() -> {
				computer.pressPower();
				computer.setConnected(key, false);
				var registries = helper.getLevel().registryAccess();
				var loaded = (CaseBlockEntity) BlockEntity.loadStatic(computer.getBlockPos(), computer.getBlockState(),
					computer.saveWithFullMetadata(registries), registries);
				var entry = loaded.busEntries().stream().filter(e -> e.key().equals(key)).findFirst()
					.orElseThrow(() -> helper.assertionException("the screen's row after reload"));
				helper.assertTrue(!entry.connected(), "still disconnected after reload");
				var console = loaded.machine().board().virtualBus().console();
				helper.assertTrue(console.screen().row(0).contains("hello"), "the console remembers what it showed");

				var reloadedScreen = (ScreenBlockEntity) BlockEntity.loadStatic(screen.getBlockPos(), screen.getBlockState(),
					screen.saveWithFullMetadata(registries), registries);
				helper.assertValueEqual(reloadedScreen.id(), screen.id(), "a screen keeps its id");
			})
			.thenSucceed();
	}

	/** The computer unloaded with its chunk and loaded again, its screens' chunk loaded all along. */
	private static CaseBlockEntity reloaded(GameTestHelper helper, CaseBlockEntity computer) {
		var registries = helper.getLevel().registryAccess();
		BlockPos at = computer.getBlockPos();
		var saved = computer.saveWithFullMetadata(registries);
		helper.getLevel().removeBlockEntity(at);
		helper.getLevel().setBlockEntity(BlockEntity.loadStatic(at, helper.getLevel().getBlockState(at), saved, registries));
		return helper.getBlockEntity(COMPUTER, CaseBlockEntity.class);
	}

	/** Writes near the console's top left and near a tier 3's bottom right, then waits for ever: Lua, so it's saved with the world. */
	private static final String WRITES_FAR = """
		board.invoke("console", "write", "hello\\27[45;150Hfar")
		while true do board.waitForInterrupt(nil, "console") end
		""";

	/** The row {@link #WRITES_FAR} writes on, from 0: one no smaller screen has. */
	private static final int FAR = 44;

	private static boolean showsFar(Terminal display) {
		return display.buffer().resolution().rows() > FAR && display.buffer().row(FAR).contains("far");
	}

	private static ItemStack chip(String program) {
		ItemStack eeprom = new ItemStack(ModItems.EEPROM);
		eeprom.set(com.payonel.modularcomputers.item.ModComponents.EEPROM_IMAGE, program);
		return eeprom;
	}

	/** A computer whose only screen is cabled finds it a tick after it loads: its console is as it was all the same. */
	@GameTest(maxTicks = 400)
	public void aConsoleOnACabledScreenKeepsItsSizeAndTextOverALoad(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		computer.parts().setItem(CaseMenu.EXP_SLOTS, ItemStack.EMPTY);
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, chip(WRITES_FAR));
		ScreenBlockEntity screen = wiredScreen(helper);
		var largest = screen.terminal().maximum();
		CaseBlockEntity[] loaded = new CaseBlockEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(onBus(computer, screen), "found"))
			.thenExecute(computer::pressPower)
			.thenWaitUntil(() -> helper.assertTrue(showsFar(screen.terminal()), "it runs"))
			.thenExecute(() -> loaded[0] = reloaded(helper, computer))
			.thenWaitUntil(() -> helper.assertTrue(onBus(loaded[0], screen), "found again"))
			.thenIdle(5)
			.thenExecute(() -> {
				var console = loaded[0].machine().board().virtualBus().console();
				helper.assertTrue(loaded[0].machine().isPowered(), "still on");
				helper.assertValueEqual(console.size(), largest, "the console's size after the load");
				helper.assertValueEqual(screen.terminal().buffer().resolution(), largest, "its screen's");
				helper.assertTrue(console.screen().row(FAR).contains("far") && showsFar(screen.terminal()), "its text");
			})
			.thenSucceed();
	}

	/**
	 * A chip listing the cabled screen for the console: it's on that screen alone, not on the
	 * computer's own, over a load too, the list on the chip's item.
	 */
	@GameTest(maxTicks = 400)
	public void theConsoleIsOnTheScreensItsChipListsOverALoad(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper, COMPUTER, true);
		ScreenBlockEntity screen = wiredScreen(helper);
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, chip(WRITES_FAR));
		CaseBlockEntity[] loaded = new CaseBlockEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(onBus(computer, screen), "found"))
			.thenExecute(() -> {
				var set = computer.machine().board().eeprom().orElseThrow()
					.setConsole(new com.payonel.modularcomputers.runtime.Arguments(List.of("id:" + screen.id())));
				helper.assertTrue(!set.failed(), "listed");
				helper.assertValueEqual(computer.parts().getItem(CaseMenu.EEPROM_SLOT).get(com.payonel.modularcomputers.item.ModComponents.NVRAM).console(),
					List.of("id:" + screen.id()), "on its item");
				computer.pressPower();
			})
			.thenWaitUntil(() -> helper.assertTrue(showsFar(screen.terminal()), "it runs"))
			.thenExecute(() -> {
				helper.assertTrue(computer.terminal().buffer().isBlank(), "not on its own screen");
				loaded[0] = reloaded(helper, computer);
			})
			.thenWaitUntil(() -> helper.assertTrue(onBus(loaded[0], screen), "found again"))
			.thenIdle(5)
			.thenExecute(() -> {
				helper.assertTrue(loaded[0].machine().isPowered(), "still on");
				helper.assertTrue(loaded[0].terminal().buffer().isBlank(), "still not on its own screen");
				helper.assertTrue(showsFar(screen.terminal()), "as it was");
				helper.assertValueEqual(loaded[0].parts().getItem(CaseMenu.EEPROM_SLOT).get(com.payonel.modularcomputers.item.ModComponents.NVRAM).console(),
					List.of("id:" + screen.id()), "the list, loaded");
				loaded[0].pressPower();
				loaded[0].pressPower();
			})
			.thenWaitUntil(() -> helper.assertTrue(showsFar(screen.terminal()), "on that screen at the next power-on"))
			.thenExecute(() -> helper.assertTrue(loaded[0].terminal().buffer().isBlank(), "and not on its own"))
			.thenSucceed();
	}

	@GameTest
	public void screensAndCablesDropThemselves(GameTestHelper helper) {
		ScreenBlockEntity screen = screen(helper, new BlockPos(1, 1, 1), Direction.SOUTH);
		var drops = Block.getDrops(screen.getBlockState(), helper.getLevel(), screen.getBlockPos(), screen);
		helper.assertTrue(drops.size() == 1 && drops.getFirst().is(ModBlocks.TIER3_SCREEN.asItem()), "a screen drops itself, got " + drops);
		cable(helper, new BlockPos(2, 1, 1));
		var cableDrops = Block.getDrops(helper.getBlockState(new BlockPos(2, 1, 1)), helper.getLevel(), helper.absolutePos(new BlockPos(2, 1, 1)), null);
		helper.assertTrue(cableDrops.size() == 1 && cableDrops.getFirst().is(ModBlocks.CABLE.asItem()), "a cable drops itself, got " + cableDrops);
		helper.succeed();
	}
}
