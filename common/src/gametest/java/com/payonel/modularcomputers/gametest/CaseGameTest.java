package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.block.CaseBlock;
import com.payonel.modularcomputers.block.CaseBlockEntity;
import com.payonel.modularcomputers.block.ModBlocks;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.command.ModCommands;
import com.payonel.modularcomputers.item.ModComponents;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.machine.Cpu;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.menu.CaseMenu;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Server game tests for a computer case (a tier 3 one). */
public class CaseGameTest {
	private static final BlockPos POS = new BlockPos(1, 1, 1);

	private static CaseBlockEntity place(GameTestHelper helper) {
		helper.setBlock(POS, ModBlocks.TIER3_CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.SOUTH));
		return helper.getBlockEntity(POS, CaseBlockEntity.class);
	}

	/**
	 * Puts parts into the case's slots, as the case view would, a charged battery to run on, and a
	 * screen in the gold slot to show on.
	 */
	private static CaseBlockEntity install(CaseBlockEntity computer, boolean cpu, boolean eeprom) {
		TestPrograms.withScreen(computer);
		computer.parts().setItem(CaseMenu.CPU_SLOT, cpu ? new ItemStack(ModItems.TIER3_CPU) : ItemStack.EMPTY);
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, eeprom ? new ItemStack(ModItems.EEPROM) : ItemStack.EMPTY);
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		if (eeprom) {
			TestPrograms.flash(computer, TestPrograms.HELLO);
		}
		return computer;
	}

	@GameTest(maxTicks = 100)
	public void aNewEepromIsLuaThatALuaCpuRuns(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		TestPrograms.withScreen(computer);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER1_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, new ItemStack(ModItems.EEPROM)); // as crafted: its Lua, not a test's program
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		computer.pressPower(); // the Lua CPU runs on its own thread; its calls are carried out on the server thread
		helper.succeedWhen(() -> {
			helper.assertTrue(computer.terminal().buffer().row(0).strip().startsWith("boot: no bootable disk"), "the EEPROM's bootloader, with no disk");
			helper.assertTrue(computer.machine().runner().map(runner -> runner.waitingFor().contains("console")).orElse(false), "then waiting for a key to try again");
		});
	}

	@GameTest(maxTicks = 100)
	public void thePowerLightIsGreenWhileItRunsAndBlinksAmberOnceItAborts(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		TestPrograms.withScreen(computer);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER1_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		ItemStack eeprom = new ItemStack(ModItems.EEPROM);
		eeprom.set(ModComponents.EEPROM_IMAGE, "board.waitForInterrupt(0.5)"); // then it returns out of its EEPROM: an abort
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, eeprom);
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		computer.pressPower();
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertBlockProperty(POS, CaseBlock.POWERED, true);
				helper.assertBlockProperty(POS, CaseBlock.ABORTED, false); // green: it runs
			})
			.thenWaitUntil(() -> helper.assertBlockProperty(POS, CaseBlock.ABORTED, true)) // blinking amber: aborted, off
			.thenExecute(() -> {
				helper.assertBlockProperty(POS, CaseBlock.POWERED, false);
				helper.assertTrue(computer.machine().lastShutdown().cause() == com.payonel.modularcomputers.machine.Shutdown.Cause.RETURNED, "why, kept for the next boot");
				computer.pressPower(); // on again
			})
			.thenWaitUntil(() -> {
				helper.assertBlockProperty(POS, CaseBlock.POWERED, true);
				helper.assertBlockProperty(POS, CaseBlock.ABORTED, false); // green again, until it returns again
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void takingRamOutFromUnderARunningProgramAbortsIt(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		TestPrograms.withScreen(computer);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER1_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM));
		ItemStack eeprom = new ItemStack(ModItems.EEPROM);
		eeprom.set(ModComponents.EEPROM_IMAGE, "board.waitForInterrupt()");
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, eeprom);
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		computer.pressPower();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(computer.machine().runner().isPresent(), "it runs"))
			.thenExecute(() -> computer.parts().setItem(CaseMenu.RAM_SLOTS, ItemStack.EMPTY))
			.thenWaitUntil(() -> {
				helper.assertTrue(computer.machine().isAborted(), "it aborts: off");
				helper.assertTrue(computer.machine().lastShutdown().cause() == com.payonel.modularcomputers.machine.Shutdown.Cause.RAM_CHANGED, "why: its RAM");
				helper.assertBlockProperty(POS, CaseBlock.ABORTED, true);
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void aProgramFlashesTheEepromAndTheNextBootRunsTheNewScript(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		TestPrograms.withScreen(computer);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER1_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		ItemStack chip = new ItemStack(ModItems.EEPROM);
		chip.set(ModComponents.EEPROM_IMAGE, """
			board.invoke("eeprom", "set", [[board.invoke("console", "write", "second script") while true do board.waitForInterrupt() end]])
			board.invoke("console", "write", "first script")
			while true do board.waitForInterrupt() end
			""");
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, chip);
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		computer.pressPower();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(computer.terminal().buffer().row(0).strip(), "first script", "the first boot runs what the chip held"))
			.thenExecute(() -> {
				helper.assertTrue(computer.parts().getItem(CaseMenu.EEPROM_SLOT).get(ModComponents.EEPROM_IMAGE).contains("second script"),
					"the program's write is on the item");
				computer.pressPower(); // off
				computer.pressPower(); // on: the CPU reads the EEPROM again
			})
			.thenWaitUntil(() -> helper.assertValueEqual(computer.terminal().buffer().row(0).strip(), "second script", "the reboot runs the new script"))
			.thenSucceed();
	}

	@GameTest(maxTicks = 300)
	public void aRunningLuaComputerIsSavedAndGoesOnWhereItWasAfterALoad(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		TestPrograms.withScreen(computer);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER1_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		ItemStack eeprom = new ItemStack(ModItems.EEPROM);
		eeprom.set(ModComponents.EEPROM_IMAGE, """
			local total = 0
			for i = 1, 6 do
			  total = total + i
			  board.invoke("console", "write", tostring(i))
			  board.waitForInterrupt(0.5)
			end
			board.invoke("console", "write", " total " .. total)
			while true do board.waitForInterrupt() end
			""");
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, eeprom);
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		computer.pressPower();
		var registries = helper.getLevel().registryAccess();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(computer.terminal().buffer().row(0).strip().startsWith("12"), "it's counting"))
			.thenExecute(() -> {
				// Saved as the world is (its VM, by Styx), then gone, and loaded again.
				net.minecraft.nbt.CompoundTag saved = computer.saveWithoutMetadata(registries);
				helper.assertTrue(saved.contains("program"), "the running program is saved");
				helper.setBlock(POS, net.minecraft.world.level.block.Blocks.AIR);
				CaseBlockEntity again = place(helper);
				again.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, registries, saved));
			})
			.thenWaitUntil(() -> {
				CaseBlockEntity again = helper.getBlockEntity(POS, CaseBlockEntity.class);
				helper.assertTrue(again.terminal().buffer().row(0).strip().endsWith("6 total 21"), "it goes on: " + again.terminal().buffer().row(0).strip());
				helper.assertTrue(TestPrograms.parked(again.machine()), "and parks");
			})
			.thenSucceed();
	}

	/** Shows what the bus says came and went, and what comes of its robotic piston's pushes, a word each. */
	private static final String WATCHES_ITS_PISTON = """
		local arm
		repeat
		  for _, device in ipairs(board.list()) do arm = device.type == "actuator" and device.id or arm end
		until arm or not board.waitForInterrupt(0.1)
		while select(2, board.read("bus", "events")) do end
		local function say(word) board.invoke("console", "write", word .. " ") end
		say("ready")
		while true do
		  board.waitForInterrupt(nil, "bus", arm)
		  for _, id in ipairs({"bus", arm}) do
		    for _, queue in ipairs({"actions", "events"}) do
		      while board.queues(id)[queue] do
		        local _, item = board.read(id, queue)
		        if not item then break end
		        say(item.event)
		      end
		    end
		  end
		end
		""";

	/** A computer on a robotic piston's cable port, running {@link #WATCHES_ITS_PISTON}. */
	private static CaseBlockEntity withPiston(GameTestHelper helper) {
		helper.setBlock(POS.above(), ModBlocks.ROBOTIC_PISTON.defaultBlockState()
			.setValue(com.payonel.modularcomputers.block.RoboticPistonBlock.FACING, Direction.DOWN)); // (its cable port against the case)
		CaseBlockEntity computer = install(place(helper), true, false);
		ItemStack eeprom = new ItemStack(ModItems.EEPROM);
		eeprom.set(ModComponents.EEPROM_IMAGE, WATCHES_ITS_PISTON);
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, eeprom);
		computer.pressPower();
		return computer;
	}

	private static void shows(GameTestHelper helper, String words) {
		String row = helper.getBlockEntity(POS, CaseBlockEntity.class).terminal().buffer().row(0).strip();
		helper.assertValueEqual(row, words, "what its program saw");
	}

	private static com.payonel.modularcomputers.device.RoboticPiston piston(GameTestHelper helper) {
		return helper.getBlockEntity(POS.above(), com.payonel.modularcomputers.block.RoboticPistonBlockEntity.class).device();
	}

	private static void push(GameTestHelper helper) {
		helper.assertTrue(!piston(helper).push(new com.payonel.modularcomputers.runtime.Arguments(List.of("up"))).failed(), "a push starts");
	}

	/** The computer as its save says, in its chunk again. */
	private static void loadAgain(GameTestHelper helper, net.minecraft.nbt.CompoundTag saved) {
		helper.getLevel().setBlockEntity(BlockEntity.loadStatic(helper.absolutePos(POS), helper.getBlockState(POS), saved, helper.getLevel().registryAccess()));
	}

	/** Its cabled devices are found before its saved program goes on: a load isn't news to it. */
	@GameTest(maxTicks = 400)
	public void aLoadedComputersProgramIsntToldItsCabledDevicesLeft(GameTestHelper helper) {
		CaseBlockEntity computer = withPiston(helper);
		helper.startSequence()
			.thenWaitUntil(() -> shows(helper, "ready"))
			.thenExecute(() -> loadAgain(helper, computer.saveWithFullMetadata(helper.getLevel().registryAccess())))
			.thenIdle(30)
			.thenExecute(() -> {
				shows(helper, "ready");
				push(helper);
			})
			.thenWaitUntil(() -> shows(helper, "ready push"))
			.thenSucceed();
	}

	/** A cabled device outlives its computer's unload: what its program had under way ends meanwhile, and its result waits for it. */
	@GameTest(maxTicks = 400)
	public void aCabledPistonsResultWaitsForItsUnloadedComputer(GameTestHelper helper) {
		CaseBlockEntity computer = withPiston(helper);
		net.minecraft.nbt.CompoundTag[] saved = new net.minecraft.nbt.CompoundTag[1];
		helper.startSequence()
			.thenWaitUntil(() -> shows(helper, "ready"))
			.thenExecute(() -> {
				push(helper);
				saved[0] = computer.saveWithFullMetadata(helper.getLevel().registryAccess());
				helper.getLevel().removeBlockEntity(helper.absolutePos(POS)); // (its chunk unloaded; the piston's, the next one, stays)
			})
			.thenIdle(40)
			.thenExecute(() -> {
				helper.assertTrue(piston(helper).queues().getFirst().used() == 1, "its push has ended, unread");
				loadAgain(helper, saved[0]);
			})
			.thenWaitUntil(() -> shows(helper, "ready push"))
			.thenSucceed();
	}

	/** Two computers a cable apart, the piston on the cable between them: where each is. */
	private static final BlockPos SECOND = POS.east(2);

	/** A tier 3 computer at {@code pos} running {@link #WATCHES_ITS_PISTON}. */
	private static CaseBlockEntity watcher(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.TIER3_CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.SOUTH));
		CaseBlockEntity computer = install(helper.getBlockEntity(pos, CaseBlockEntity.class), true, false);
		ItemStack eeprom = new ItemStack(ModItems.EEPROM);
		eeprom.set(ModComponents.EEPROM_IMAGE, WATCHES_ITS_PISTON);
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, eeprom);
		return computer;
	}

	private static void shows(GameTestHelper helper, BlockPos pos, String words) {
		helper.assertValueEqual(helper.getBlockEntity(pos, CaseBlockEntity.class).terminal().buffer().row(0).strip(), words, "what its program saw");
	}

	/**
	 * Two computers on one piston's cable (the user's): the first unloads with its push's result
	 * unread; the second takes the piston at once, never kept from it, and sees nothing of the
	 * first's; the first, back once the second's gone, hears its piston begin again, and nothing of
	 * either's results.
	 */
	@GameTest(maxTicks = 800)
	public void aPistonTakenByAnotherComputerStartsOver(GameTestHelper helper) {
		BlockPos cable = POS.east();
		BlockPos above = cable.above();
		helper.setBlock(above, ModBlocks.ROBOTIC_PISTON.defaultBlockState()
			.setValue(com.payonel.modularcomputers.block.RoboticPistonBlock.FACING, Direction.DOWN)); // (its cable port against the cable)
		CaseBlockEntity first = watcher(helper, POS);
		BlockPos at = helper.absolutePos(cable);
		helper.getLevel().setBlock(at, com.payonel.modularcomputers.block.CableBlock.withConnections(helper.getLevel(), at, ModBlocks.CABLE.defaultBlockState()), Block.UPDATE_ALL);
		var piston = helper.getBlockEntity(above, com.payonel.modularcomputers.block.RoboticPistonBlockEntity.class).device();
		Runnable push = () -> helper.assertTrue(!piston.push(new com.payonel.modularcomputers.runtime.Arguments(List.of("up"))).failed(), "a push starts");
		first.pressPower();
		net.minecraft.nbt.CompoundTag[] saved = new net.minecraft.nbt.CompoundTag[1];
		helper.startSequence()
			.thenWaitUntil(() -> shows(helper, POS, "ready"))
			.thenExecute(() -> {
				push.run();
				saved[0] = first.saveWithFullMetadata(helper.getLevel().registryAccess());
				helper.getLevel().removeBlockEntity(helper.absolutePos(POS)); // (its chunk unloaded; the piston's stays)
			})
			.thenIdle(40)
			.thenExecute(() -> {
				helper.assertTrue(piston.queues().getFirst().used() == 1, "the first's push has ended, unread");
				watcher(helper, SECOND).pressPower();
			})
			.thenWaitUntil(() -> shows(helper, SECOND, "ready"))
			.thenIdle(20)
			.thenExecute(() -> {
				shows(helper, SECOND, "ready"); // (nothing of the first's)
				push.run();
			})
			.thenWaitUntil(() -> shows(helper, SECOND, "ready push"))
			.thenExecute(() -> {
				push.run();
				helper.getLevel().removeBlockEntity(helper.absolutePos(SECOND)); // (unloaded too, its push under way)
				helper.getLevel().setBlockEntity(BlockEntity.loadStatic(helper.absolutePos(POS), helper.getBlockState(POS), saved[0], helper.getLevel().registryAccess()));
			})
			.thenWaitUntil(() -> shows(helper, POS, "ready left joined"))
			.thenIdle(20)
			.thenExecute(() -> shows(helper, POS, "ready left joined")) // (nothing of the second's)
			.thenSucceed();
	}

	/** A piston whose arm is broken breaks (as the game's own), so its computer hears it leave the bus. */
	@GameTest(maxTicks = 400)
	public void aPistonWhoseArmIsBrokenLeavesItsComputersBus(GameTestHelper helper) {
		CaseBlockEntity computer = withPiston(helper);
		var type = com.payonel.modularcomputers.bus.DeviceType.ACTUATOR;
		helper.startSequence()
			.thenWaitUntil(() -> shows(helper, "ready"))
			.thenExecute(() -> {
				helper.assertTrue(computer.machine().board().bus().devices().stream().anyMatch(device -> device.type() == type), "on its bus");
				piston(helper).extend(new com.payonel.modularcomputers.runtime.Arguments(List.of("up")));
			})
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.ROBOTIC_PISTON_ARM, POS.above(2)))
			.thenExecute(() -> helper.getLevel().destroyBlock(helper.absolutePos(POS.above(2)), true))
			.thenWaitUntil(() -> helper.assertTrue(computer.machine().board().bus().devices().stream().noneMatch(device -> device.type() == type), "off its bus"))
			.thenExecute(() -> helper.assertBlockNotPresent(ModBlocks.ROBOTIC_PISTON, POS.above()))
			.thenSucceed();
	}

	@GameTest(maxTicks = 100)
	public void aComputerLoadedOnWithoutItsProgramAborts(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true); // a Java program: it can't be saved
		computer.pressPower();
		var registries = helper.getLevel().registryAccess();
		net.minecraft.nbt.CompoundTag saved = computer.saveWithoutMetadata(registries);
		helper.assertTrue(!saved.contains("program"), "nothing saved to go on with");
		computer.pressPower(); // (this one's off; the saved one comes back)
		helper.setBlock(POS, net.minecraft.world.level.block.Blocks.AIR);
		CaseBlockEntity again = place(helper);
		again.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, registries, saved));
		helper.succeedWhen(() -> {
			helper.assertTrue(again.machine().isAborted(), "off, blinking: never on with nothing running");
			helper.assertTrue(again.machine().lastShutdown().cause() == com.payonel.modularcomputers.machine.Shutdown.Cause.UNSAVED, "why: " + again.machine().lastShutdown());
			helper.assertBlockProperty(POS, CaseBlock.ABORTED, true);
		});
	}

	@GameTest
	public void placedComputerIsOffAndEmptyWithItsDevicesOnTheBus(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		Machine machine = computer.machine();
		helper.assertTrue(!machine.isPowered(), "a new computer should be off");
		helper.assertTrue(computer.terminal().buffer().isBlank(), "an off computer's display should be blank");
		helper.assertTrue(computer.parts().isEmpty(), "a new computer has no CPU or EEPROM");
		helper.assertTrue(machine.board().cpu().isEmpty() && machine.board().eeprom().isEmpty(), "nothing installed");
		helper.assertBlockProperty(POS, CaseBlock.READY, false);
		helper.assertTrue(machine.board().bus().devices().isEmpty() && computer.busEntries().isEmpty(), "no CPU, no bus");
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		helper.assertTrue(machine.board().bus().devices().isEmpty(), "with a CPU and nothing else: an empty bus (no built-in terminal)");
		helper.assertBlockProperty(POS, CaseBlock.SCREEN, false);
		TestPrograms.withScreen(computer);
		helper.assertValueEqual(machine.board().bus().devices().stream().map(device -> device.type()).toList(),
			List.of(DeviceType.TERMINAL), "a screen in the gold slot is its terminal");
		helper.assertBlockProperty(POS, CaseBlock.SCREEN, true);
		helper.succeed();
	}

	@GameTest
	public void slotsInstallPartsAndTheCpuShowsInTheBlockState(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		helper.assertTrue(computer.machine().board().cpu().isPresent(), "CPU slot should install a CPU");
		helper.assertTrue(computer.machine().board().eeprom().isPresent(), "EEPROM slot should install an EEPROM");
		helper.assertBlockProperty(POS, CaseBlock.READY, true);
		install(computer, false, true);
		helper.assertTrue(computer.machine().board().cpu().isEmpty(), "emptying the slot removes the CPU");
		helper.assertBlockProperty(POS, CaseBlock.READY, false);
		helper.succeed();
	}

	@GameTest
	public void slotsOnlyTakeTheirOwnPart(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		CaseMenu menu = (CaseMenu) computer.createMenu(0, player.getInventory(), player);
		var parts = new java.util.ArrayList<>(List.of(ModItems.TIER3_CPU, ModItems.EEPROM, ModItems.TIER1_RAM, ModItems.TIER1_HARD_DISK));
		parts.addAll(ModItems.CARDS.keySet());
		parts.addAll(ModItems.BATTERIES);
		for (int slot = 0; slot < CaseMenu.PART_SLOTS; slot++) {
			for (var part : parts) {
				boolean placed = menu.slots.get(slot).mayPlace(new ItemStack(part));
				// (A slot the tier doesn't have takes nothing: tier 3 has 3 SATA slots of the board's 4.)
				helper.assertValueEqual(placed, menu.slots.get(slot).isActive() && (takes(slot) == part || slot >= CaseMenu.EXP_SLOTS && ModItems.CARDS.containsKey(part)
					|| CaseMenu.isBatteryBay(slot) && ModItems.BATTERIES.contains(part)),
					"slot " + slot + " taking " + part);
			}
			helper.assertValueEqual(menu.slots.get(slot).getMaxStackSize(), 1, "slot " + slot + " holds one");
		}
		helper.succeed();
	}

	/** The one part each non-expansion slot takes. */
	private static net.minecraft.world.item.Item takes(int slot) {
		if (slot == CaseMenu.CPU_SLOT) {
			return ModItems.TIER3_CPU;
		} else if (slot == CaseMenu.EEPROM_SLOT) {
			return ModItems.EEPROM;
		} else if (CaseMenu.isBatteryBay(slot)) {
			return null; // any battery
		} else if (slot < CaseMenu.SATA_SLOTS) {
			return ModItems.TIER1_RAM;
		}
		return slot < CaseMenu.EXP_SLOTS ? ModItems.TIER1_HARD_DISK : null;
	}

	@GameTest
	public void theEepromIsOnTheBusAndEveryCardKindIsADeviceButNotTheBatteries(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		computer.parts().setItem(CaseMenu.EXP_SLOTS, new ItemStack(ModItems.REDSTONE_CARD));
		computer.parts().setItem(CaseMenu.EXP_SLOTS + 1, new ItemStack(ModItems.BLUETOOTH_CARD));
		computer.parts().setItem(CaseMenu.EXP_SLOTS + 2, new ItemStack(ModItems.WEATHER_SENSOR_CARD));
		helper.assertValueEqual(busKeys(computer), List.of("eeprom", "exp:0", "exp:1", "exp:2"), "default order: no battery");
		helper.assertValueEqual(busTypes(computer), List.of(DeviceType.EEPROM,
			DeviceType.REDSTONE, DeviceType.BLUETOOTH, DeviceType.WEATHER), "each reports its class");
		var entries = computer.busEntries();
		helper.assertValueEqual(entries.get(0).location().getString(), "ROM", "the EEPROM sits in the ROM socket");
		helper.assertValueEqual(entries.get(0).slot(), CaseMenu.EEPROM_SLOT, "its row goes with its slot");
		helper.assertValueEqual(entries.get(1).name().getString(), "Redstone Card", "card names");
		var bus = computer.machine().board().bus();
		for (String address : List.of("eeprom", "exp:0")) {
			String id = bus.id(address);
			helper.assertTrue(id != null && id.startsWith("id:") && bus.device(id).equals(bus.device(address)), "every part has an id it answers to: " + address);
		}
		helper.assertTrue(computer.machine().board().eeprom().isPresent(), "the CPU still finds the EEPROM in its slot");
		helper.succeed();
	}

	private static List<DeviceType> busTypes(CaseBlockEntity computer) {
		return computer.machine().board().bus().devices().stream().map(device -> device.type()).toList();
	}

	/** The bus order's keys. */
	static List<String> busKeys(CaseBlockEntity computer) {
		return computer.busEntries().stream().map(com.payonel.modularcomputers.board.BoardAssembly.BusEntry::key).toList();
	}

	@GameTest
	public void drivesAndCardsJoinTheBusInTheirSlotsOrder(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		computer.parts().setItem(CaseMenu.SATA_SLOTS + 1, new ItemStack(ModItems.TIER1_HARD_DISK));
		computer.parts().setItem(CaseMenu.EXP_SLOTS, new ItemStack(ModItems.TIER2_WLAN_CARD));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER1_RAM)); // RAM is not a bus device
		helper.assertValueEqual(busKeys(computer), List.of("sata:1", "exp:0"), "attached in default order");
		helper.assertValueEqual(busTypes(computer), List.of(DeviceType.STORAGE, DeviceType.NETWORK), "bus");

		helper.assertTrue(!computer.moveDevice("exp:0", true) && !computer.moveDevice("sata:1", false), "the case's devices don't move");
		helper.assertValueEqual(computer.busEntries().stream().map(com.payonel.modularcomputers.board.BoardAssembly.BusEntry::position).toList(), List.of(3, 6),
			"numbered by fixed place, with gaps for empty slots");

		java.util.UUID serial = computer.parts().getItem(CaseMenu.EXP_SLOTS).get(com.payonel.modularcomputers.item.ModComponents.SERIAL);
		helper.assertTrue(serial != null, "a card gets a serial number in a computer");
		helper.assertValueEqual(computer.machine().board().bus().device("id:" + serial), computer.machine().board().bus().device("exp:0"),
			"a card answers to its id as well as its slot's path");

		computer.parts().setItem(CaseMenu.SATA_SLOTS, new ItemStack(ModItems.TIER1_HARD_DISK));
		helper.assertValueEqual(busKeys(computer), List.of("sata:0", "sata:1", "exp:0"), "a new drive goes in its slot's place");
		computer.parts().setItem(CaseMenu.EXP_SLOTS, ItemStack.EMPTY);
		helper.assertValueEqual(busKeys(computer), List.of("sata:0", "sata:1"), "a removed card drops out");
		helper.succeed();
	}

	@GameTest
	public void busEntriesNameEachDeviceAndWhereItIs(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		computer.parts().setItem(CaseMenu.SATA_SLOTS + 2, new ItemStack(ModItems.TIER1_HARD_DISK));
		computer.parts().setItem(CaseMenu.EXP_SLOTS + 3, new ItemStack(ModItems.TIER2_WLAN_CARD));
		var entries = computer.busEntries();
		TestPrograms.withScreen(computer);
		entries = computer.busEntries();
		helper.assertValueEqual(entries.get(0).name().getString(), "Tier 1 Hard Disk", "drive name");
		helper.assertValueEqual(entries.get(0).location().getString(), "SATA 3", "drive location");
		helper.assertValueEqual(entries.get(1).name().getString(), "Tier 3 Screen", "a screen in the gold slot");
		helper.assertValueEqual(entries.get(1).location().getString(), "EXP 1", "its place");
		helper.assertValueEqual(entries.get(2).location().getString(), "EXP 4", "card location");
		helper.succeed();
	}

	@GameTest
	public void theCaseOrderIsItsSlotsOrderAfterAReloadToo(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		computer.parts().setItem(CaseMenu.EXP_SLOTS, new ItemStack(ModItems.TIER2_WLAN_CARD));
		computer.parts().setItem(CaseMenu.SATA_SLOTS, new ItemStack(ModItems.TIER1_HARD_DISK));
		var registries = helper.getLevel().registryAccess();
		var loaded = (CaseBlockEntity) BlockEntity.loadStatic(computer.getBlockPos(), computer.getBlockState(),
			computer.saveWithFullMetadata(registries), registries);
		helper.assertValueEqual(busKeys(loaded), List.of("sata:0", "exp:0"), "bus order after reload");
		helper.assertValueEqual(busTypes(loaded).get(0), DeviceType.STORAGE, "the machine's bus after reload");
		helper.succeed();
	}

	@GameTest
	public void withoutCpuPressingPowerIsRefusedWithABriefGreenFlash(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), false, true);
		helper.assertValueEqual(computer.pressPower(), Machine.PowerPress.NO_CPU, "press result");
		helper.assertTrue(!computer.machine().isPowered(), "a computer without a CPU stays off");
		helper.assertBlockProperty(POS, CaseBlock.READY, false);
		helper.assertBlockProperty(POS, CaseBlock.POWERED, true); // the attempt shows faded green
		helper.assertTrue(computer.terminal().buffer().isBlank(), "nothing runs without a CPU");
		helper.runAfterDelay(CaseBlock.ATTEMPT_TICKS + 1, () -> {
			helper.assertBlockProperty(POS, CaseBlock.POWERED, false); // back to faded red
			helper.assertTrue(!computer.machine().isPowered(), "still off");
			helper.succeed();
		});
	}

	@GameTest
	public void pullingTheCpuFromARunningComputerTurnsItOff(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		computer.pressPower();
		helper.assertBlockProperty(POS, CaseBlock.POWERED, true);
		computer.parts().setItem(CaseMenu.CPU_SLOT, ItemStack.EMPTY);
		helper.assertTrue(!computer.machine().isPowered(), "pulling the CPU should cut power");
		helper.assertBlockProperty(POS, CaseBlock.POWERED, false);
		helper.assertBlockProperty(POS, CaseBlock.READY, false);
		helper.assertTrue(computer.terminal().buffer().isBlank(), "the display goes dark");
		helper.succeed();
	}

	@GameTest
	public void insertingACpuDoesNotTurnTheComputerOn(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), false, true);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		helper.assertTrue(!computer.machine().isPowered(), "a new CPU waits for the power button");
		helper.assertBlockProperty(POS, CaseBlock.POWERED, false);
		helper.assertBlockProperty(POS, CaseBlock.READY, true);
		helper.succeed();
	}

	@GameTest
	public void cpuWithoutEepromAbortsAndItsLightBlinks(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, false);
		computer.pressPower();
		helper.assertTrue(computer.machine().isAborted(), "off, aborted");
		helper.assertValueEqual(computer.machine().lastShutdown().message(), Cpu.NO_EEPROM, "why, for the next boot");
		helper.assertBlockProperty(POS, CaseBlock.POWERED, false);
		helper.assertBlockProperty(POS, CaseBlock.ABORTED, true);
		helper.succeed();
	}

	@GameTest
	public void sneakRightClickTogglesPower(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		Machine machine = computer.machine();
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		player.setShiftKeyDown(true);

		helper.useBlock(POS, player);
		helper.assertTrue(machine.isPowered(), "sneak + right-click should turn the computer on");
		helper.assertBlockProperty(POS, CaseBlock.POWERED, true);
		helper.assertValueEqual(computer.terminal().buffer().row(0).strip(), TestPrograms.GREETING, "first display row");

		helper.useBlock(POS, player);
		helper.assertTrue(!machine.isPowered(), "a second sneak + right-click should turn it off");
		helper.assertTrue(computer.terminal().buffer().isBlank(), "turning off should blank the display");
		helper.succeed();
	}

	/** A right-click on the computer's back face at texel (u, v), as seen from behind. Placed facing south. */
	private static BlockHitResult backClick(GameTestHelper helper, double u, double v) {
		// Facing south, the back faces north; from behind (looking south) right is west (-X).
		BlockPos abs = helper.absolutePos(POS);
		Vec3 location = new Vec3(abs.getX() + 1 - u / 16, abs.getY() + 1 - v / 16, abs.getZ());
		return new BlockHitResult(location, Direction.NORTH, abs, false);
	}

	@GameTest
	public void backPowerButtonTogglesWithoutSneaking(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);

		helper.useBlock(POS, player, backClick(helper, 11.5, 11.5));
		helper.assertTrue(computer.machine().isPowered(), "the back power button should turn the computer on");
		helper.assertBlockProperty(POS, CaseBlock.POWERED, true);
		helper.assertValueEqual(computer.terminal().buffer().row(0).strip(), TestPrograms.GREETING, "first display row");

		helper.useBlock(POS, player, backClick(helper, 11.5, 11.5));
		helper.assertTrue(!computer.machine().isPowered(), "pressing it again should turn the computer off");
		helper.assertBlockProperty(POS, CaseBlock.POWERED, false);
		helper.succeed();
	}

	@GameTest
	public void restOfTheBackDoesNotTogglePower(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		helper.useBlock(POS, player, backClick(helper, 4.5, 11.5));
		helper.useBlock(POS, player, backClick(helper, 7.5, 4.5));
		helper.assertTrue(!computer.machine().isPowered(), "only the power button should toggle power");
		helper.succeed();
	}

	@GameTest
	public void caseWindowOnTheBackOpensTheCaseView(GameTestHelper helper) {
		place(helper);
		ServerPlayer player = GameTests.serverPlayer(helper);
		helper.useBlock(POS, player, backClick(helper, 7.5, 4.5));
		helper.assertTrue(player.containerMenu instanceof CaseMenu menu && menu.pos().equals(helper.absolutePos(POS)),
			"the case window should open this computer's case view, got " + player.containerMenu);
		helper.succeed();
	}

	@GameTest
	public void itemsStackExceptThoseThatWillHoldData(GameTestHelper helper) {
		for (var item : ModCommands.modItems()) {
			boolean holdsData = ModItems.EEPROMS.contains(item) || ModItems.HARD_DISKS.contains(item)
				|| item == ModItems.TIER1_BOT_GOLEM || item == ModItems.TIER2_BOT_GOLEM // (its parts and its board's id)
				|| item == ModItems.CRAFTING_CARD // (its slots' items)
				|| item == ModItems.TIER2_BOT_GOLEM_TORSO; // (a golem's parts, as the golem's)
			helper.assertValueEqual(new ItemStack(item).getMaxStackSize(), holdsData ? 1 : 64, "how many " + item + " stack");
		}
		helper.assertTrue(ItemStack.isSameItemSameComponents(ModItems.TIER1_BATTERY.charged(), ModItems.TIER1_BATTERY.charged()),
			"batteries of the same charge stack");
		helper.assertTrue(!ItemStack.isSameItemSameComponents(ModItems.TIER1_BATTERY.charged(), new ItemStack(ModItems.TIER1_BATTERY)),
			"not with a different charge");
		CaseBlockEntity computer = place(helper);
		ItemStack two = new ItemStack(ModItems.TIER1_RAM, 2);
		computer.parts().setItem(CaseMenu.RAM_SLOTS, two.copyWithCount(1));
		helper.assertValueEqual(computer.parts().getMaxStackSize(), 1, "each part slot holds one");
		helper.succeed();
	}

	@GameTest
	public void giveAllGivesEveryModItem(GameTestHelper helper) {
		ServerPlayer player = GameTests.serverPlayer(helper);
		int given = ModCommands.giveAll(player);
		helper.assertValueEqual(given, ModCommands.modItems().size(), "items given");
		for (var item : List.of(ModBlocks.TIER3_CASE.asItem(), ModItems.TIER3_CPU, ModItems.EEPROM)) {
			helper.assertTrue(player.getInventory().contains(new ItemStack(item)), "should have " + item);
		}
		var hotbar = java.util.stream.IntStream.range(0, ModCommands.hotbarFirst().size())
			.mapToObj(slot -> player.getInventory().getItem(slot).getItem()).toList();
		helper.assertValueEqual(hotbar, ModCommands.hotbarFirst(), "the computer's essentials first, in the hotbar");
		helper.succeed();
	}

	@GameTest
	public void plainRightClickDoesNotTogglePower(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		helper.useBlock(POS, helper.makeMockPlayer(GameType.SURVIVAL));
		helper.assertTrue(!computer.machine().isPowered(), "right-click without sneaking should only open the display");
		helper.succeed();
	}

	@GameTest
	public void stateSurvivesSaveAndLoad(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		int blank = computer.terminal().buffer().background(3, 3);
		TestPrograms.flash(computer, board -> { // colored cells and a moved cursor
			board.invoke("console", "write", "\u001B[44m\u001B[2J\u001B[Hhello\r\n");
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		computer.pressPower();
		helper.assertTrue(computer.terminal().buffer().background(3, 3) != blank, "colored");
		var registries = helper.getLevel().registryAccess();
		BlockState state = computer.getBlockState();
		BlockEntity loaded = BlockEntity.loadStatic(computer.getBlockPos(), state, computer.saveWithFullMetadata(registries), registries);
		helper.assertTrue(loaded instanceof CaseBlockEntity, "should reload as a case");
		CaseBlockEntity reloaded = (CaseBlockEntity) loaded;
		helper.assertTrue(reloaded.machine().isPowered(), "a powered computer should still be powered after reload");
		helper.assertValueEqual(reloaded.machine().uptime(), computer.machine().uptime(), "its clock goes on from where it was");
		helper.assertTrue(reloaded.parts().getItem(CaseMenu.CPU_SLOT).is(ModItems.TIER3_CPU), "CPU after reload");
		helper.assertTrue(reloaded.machine().board().cpu().isPresent(), "CPU installed after reload");
		helper.assertValueEqual(reloaded.terminal().buffer().rows(), computer.terminal().buffer().rows(), "display text after reload");
		helper.assertValueEqual(reloaded.terminal().buffer().background(3, 3), computer.terminal().buffer().background(3, 3), "display colors after reload");
		var console = reloaded.machine().board().virtualBus().console();
		helper.assertValueEqual(console.decoder().row(), 1, "console cursor after reload");
		helper.assertValueEqual(java.util.Arrays.toString(console.decoder().state()),
			java.util.Arrays.toString(computer.machine().board().virtualBus().console().decoder().state()), "console colors after reload");
		helper.assertValueEqual(java.util.Arrays.toString(reloaded.terminal().decoder().state()),
			java.util.Arrays.toString(computer.terminal().decoder().state()), "the terminal's cursor and colors after reload");
		helper.succeed();
	}

	/** What a cell of a changed row costs on the wire, at most: its character and its two colors (3 bytes each), and a little. */
	private static final int BYTES_PER_CELL = 8;

	@GameTest
	public void aChangedRowGoesToPlayersAloneNotTheWholeBlock(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), true, true);
		computer.pressPower();
		var registries = helper.getLevel().registryAccess();
		int whole;
		try {
			var bytes = new java.io.ByteArrayOutputStream();
			net.minecraft.nbt.NbtIo.write(computer.getUpdateTag(registries), new java.io.DataOutputStream(bytes));
			whole = bytes.size();
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
		computer.terminal().buffer().takeDirtyRows(); // sent already
		computer.terminal().write("a");
		var payload = com.payonel.modularcomputers.network.ScreenRowsPayload.changes(com.payonel.modularcomputers.network.HostRef.of(computer.getBlockPos()), computer.terminal());
		var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
		com.payonel.modularcomputers.network.ScreenRowsPayload.CODEC.encode(buf, payload);
		int rows = buf.readableBytes();
		com.payonel.modularcomputers.ModularComputers.LOGGER.info("A typed key: {} bytes as changed rows, {} bytes as the whole block", rows, whole);
		helper.assertValueEqual(payload.rows().size(), 1, "one row changed");
		int columns = computer.terminal().buffer().resolution().columns();
		helper.assertTrue(rows < columns * BYTES_PER_CELL && rows * 10 < whole, "a row is small: " + rows + " bytes (" + columns + " columns), the whole block " + whole);
		helper.succeed();
	}

	@GameTest
	public void theBusHoldsWhatItsCpuTierAllows(GameTestHelper helper) {
		CaseBlockEntity computer = install(place(helper), false, true);
		for (int lane = 0; lane < CaseMenu.LANES; lane++) {
			computer.parts().setItem(CaseMenu.SATA_SLOTS + lane, new ItemStack(ModItems.TIER1_HARD_DISK));
			computer.parts().setItem(CaseMenu.EXP_SLOTS + lane, new ItemStack(ModItems.TIER2_WLAN_CARD));
		}
		computer.parts().setItem(CaseMenu.UPS_SLOT + 1, ModItems.TIER1_BATTERY.charged());
		computer.parts().setItem(CaseMenu.UPS_SLOT + 2, ModItems.TIER1_BATTERY.charged());
		helper.assertTrue(computer.machine().board().bus().devices().isEmpty(), "no CPU, no bus");
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER1_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		var bus = computer.machine().board().bus();
		helper.assertValueEqual(bus.status().capacity(), 4, "a tier 1 CPU's bus");
		helper.assertValueEqual(bus.devices().size(), 4, "the case's own count too: only the first 4 of its 9 fit");
		helper.assertValueEqual(computer.busEntries().size(), 4, "and the bus order lists only those");
		helper.assertTrue(bus.status().overflow(), "and it says so");
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM)); // no RAM, no boot
		helper.assertValueEqual(bus.status().capacity(), 64, "a tier 3 CPU's bus");
		helper.assertValueEqual(bus.devices().size(), 9, "everything fits (ROM, 4 disks, 4 cards; batteries aren't on the bus)");
		helper.succeed();
	}

	@GameTest
	public void dropsItself(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		var drops = Block.getDrops(computer.getBlockState(), helper.getLevel(), helper.absolutePos(POS), computer);
		helper.assertTrue(drops.size() == 1 && drops.getFirst().is(ModBlocks.TIER3_CASE.asItem()),
			"should drop one tier 3 case, got " + drops);
		helper.succeed();
	}

	@GameTest
	public void breakingKeepsItsPartsInsideItsItem(GameTestHelper helper) {
		CaseBlockEntity computer = place(helper);
		install(computer, true, true);
		var drops = net.minecraft.world.level.block.Block.getDrops(computer.getBlockState(), helper.getLevel(), computer.getBlockPos(), computer);
		helper.assertValueEqual(drops.size(), 1, "one item");
		var inside = drops.getFirst().getOrDefault(net.minecraft.core.component.DataComponents.CONTAINER,
			net.minecraft.world.item.component.ItemContainerContents.EMPTY).nonEmptyItemCopyStream().map(ItemStack::getItem).toList();
		helper.assertTrue(inside.contains(ModItems.TIER3_CPU) && inside.contains(ModItems.EEPROM), "with its parts in it, got " + inside);
		helper.destroyBlock(POS);
		helper.assertItemEntityNotPresent(ModItems.TIER3_CPU, POS, 2);
		helper.assertItemEntityNotPresent(ModItems.EEPROM, POS, 2);
		helper.succeed();
	}
}
