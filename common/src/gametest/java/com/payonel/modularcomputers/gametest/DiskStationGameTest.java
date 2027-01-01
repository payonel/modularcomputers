package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.block.CaseBlock;
import com.payonel.modularcomputers.block.CaseBlockEntity;
import com.payonel.modularcomputers.block.CableBlock;
import com.payonel.modularcomputers.block.DiskStationBlock;
import com.payonel.modularcomputers.block.DiskStationBlockEntity;
import com.payonel.modularcomputers.block.ModBlocks;
import com.payonel.modularcomputers.device.DiskStation;
import com.payonel.modularcomputers.item.ModComponents;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.menu.CaseMenu;
import com.payonel.modularcomputers.menu.DiskStationMenu;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.Block;

/**
 * The Disk Station in the world (user design): its actions on its disk's files (on the host), power
 * from its battery, its GUI's buttons, a wired computer's bus holding it and its disks (the source
 * only read), and its recipe using a disk up (its files go).
 */
public class DiskStationGameTest {
	private static final BlockPos POS = new BlockPos(3, 1, 3);
	/** How long the test computer's program waits at a time (it waits on, so its devices take data). */
	private static final double WAIT_SECONDS = 1000;

	/** A station facing south, with a tier 1 disk to work on and, when {@code battery}, a charged battery. */
	private static DiskStationBlockEntity station(GameTestHelper helper, boolean battery) {
		helper.setBlock(POS, ModBlocks.DISK_STATION.defaultBlockState().setValue(DiskStationBlock.FACING, Direction.SOUTH));
		DiskStationBlockEntity station = helper.getBlockEntity(POS, DiskStationBlockEntity.class);
		station.cards().setItem(DiskStationBlockEntity.TARGET, new ItemStack(ModItems.TIER1_HARD_DISK));
		if (battery) {
			station.cards().setItem(DiskStationBlockEntity.BATTERY, ModItems.TIER1_BATTERY.charged());
		}
		return station;
	}

	private static Path folder(GameTestHelper helper, DiskStationBlockEntity station, int slot) {
		UUID serial = station.cards().getItem(slot).get(ModComponents.SERIAL);
		return CaseBlockEntity.diskFolder(helper.getLevel().getServer(), serial);
	}

	private static List<String> files(Path folder) {
		try (var paths = Files.list(folder)) {
			return paths.map(path -> path.getFileName().toString()).sorted().toList();
		} catch (java.io.IOException e) {
			return List.of();
		}
	}

	@GameTest
	public void itsActionsChangeItsDisksFilesOnTheHost(GameTestHelper helper) {
		DiskStationBlockEntity station = station(helper, true);
		Path folder = folder(helper, station, DiskStationBlockEntity.TARGET);
		helper.assertTrue(files(folder).contains("init.lua"), "a new disk comes with mcos: " + files(folder));
		station.act("format");
		helper.assertValueEqual(files(folder), List.of(), "formatted: empty, on the host too");
		station.act("install");
		helper.assertTrue(files(folder).contains("init.lua") && files(folder).contains("bin"), "mcos installed");
		station.act("wipe");
		helper.assertTrue(!Files.exists(folder), "wiped: no filesystem (a raw disk)");
		helper.assertValueEqual(station.disk(DiskStationBlockEntity.TARGET).getMode(new com.payonel.modularcomputers.runtime.Arguments(List.of())).first(),
			"raw", "raw");
		helper.assertValueEqual(ModComponents.diskFormat(station.cards().getItem(DiskStationBlockEntity.TARGET)), "raw", "the item says it (its tooltip)");
		helper.succeed();
	}

	/** What a reload of a station's entity gives: a new one, loaded from its save, in its level as a chunk's load puts it. */
	private static DiskStationBlockEntity reloaded(GameTestHelper helper, DiskStationBlockEntity station) {
		var registries = helper.getLevel().registryAccess();
		var state = station.getBlockState();
		var saved = station.saveWithFullMetadata(registries);
		station.setRemoved(); // (its chunk unloaded: it lets its disks go, so the loaded one holds them)
		var loaded = (DiskStationBlockEntity) net.minecraft.world.level.block.entity.BlockEntity.loadStatic(station.getBlockPos(), state, saved, registries);
		loaded.setLevel(helper.getLevel()); // (as the chunk puts it in its level: its disks are made then)
		return loaded;
	}

	@GameTest
	public void itsDisksReportsOfChangesWaitingAreKeptThroughASave(GameTestHelper helper) {
		DiskStationBlockEntity station = station(helper, false);
		var disk = station.disk(DiskStationBlockEntity.TARGET);
		disk.accepting(true); // (a running computer has it: its changes are kept for its program)
		disk.mkdir(new com.payonel.modularcomputers.runtime.Arguments(List.of("made")));
		helper.assertTrue(Queued.waiting(disk), "its change waits");
		DiskStationBlockEntity loaded = reloaded(helper, station);
		var after = loaded.disk(DiskStationBlockEntity.TARGET);
		helper.assertTrue(after != null && Queued.waiting(after), "its change still waits after a reload (a save isn't a power cut)");
		Object change = Queued.next(after);
		helper.assertTrue(change instanceof java.util.Map<?, ?> map && String.valueOf(map.get("path")).endsWith("made"), "the change it was, got " + change);
		loaded.cards().setItem(DiskStationBlockEntity.TARGET, ItemStack.EMPTY);
		loaded.cards().setItem(DiskStationBlockEntity.TARGET, station.cards().getItem(DiskStationBlockEntity.TARGET).copy());
		var again = loaded.disk(DiskStationBlockEntity.TARGET);
		helper.assertTrue(again != null && !Queued.waiting(again), "a disk put in later has none of what the load brought");
		loaded.setRemoved(); // (it was never in the world: let its disk go)
		helper.succeed();
	}

	/** How each action went, a program's or one a player pressed, waits for its program through a save. */
	@GameTest
	public void itsResultsWaitingAreKeptThroughASave(GameTestHelper helper) {
		DiskStationBlockEntity station = station(helper, true);
		station.device().accepting(true); // (a running computer has it)
		station.act("format");
		Object number = station.device().wipe(new com.payonel.modularcomputers.runtime.Arguments(List.of())).first();
		DiskStationBlockEntity loaded = reloaded(helper, station);
		Object pressed = Queued.raw(loaded.device(), "actions");
		helper.assertTrue(pressed instanceof java.util.Map<?, ?> map && "format".equals(map.get("event")) && Boolean.TRUE.equals(map.get("ok")) && map.get("action") instanceof Long,
			"a button's action has a number and a result, as a program's, got " + pressed);
		Object result = Queued.next(loaded.device());
		helper.assertTrue(result instanceof java.util.Map<?, ?> map && "wipe".equals(map.get("event")) && Boolean.TRUE.equals(map.get("ok")),
			"its result still waits after a reload, got " + result + " for " + number);
		loaded.setRemoved(); // (it was never in the world: let its disk go)
		helper.succeed();
	}

	/** Its battery pays for what it did, never for what it refused. */
	@GameTest
	public void itsBatteryPaysOnlyForWhatsDone(GameTestHelper helper) {
		DiskStationBlockEntity station = station(helper, true);
		ItemStack battery = station.cards().getItem(DiskStationBlockEntity.BATTERY);
		int full = com.payonel.modularcomputers.item.BatteryItem.charge(battery).units();
		station.act("wipe");
		int after = com.payonel.modularcomputers.item.BatteryItem.charge(battery).units();
		helper.assertTrue(after < full, "a wipe paid for: " + after + " of " + full);
		station.act("update"); // (a raw disk has no files to update)
		station.act("clone"); // (no source)
		helper.assertValueEqual(com.payonel.modularcomputers.item.BatteryItem.charge(battery).units(), after, "what it refused, free");
		helper.succeed();
	}

	@GameTest
	public void withoutPowerItDoesNothing(GameTestHelper helper) {
		DiskStationBlockEntity station = station(helper, false);
		Path folder = folder(helper, station, DiskStationBlockEntity.TARGET);
		station.act("format");
		helper.assertTrue(files(folder).contains("init.lua"), "nothing done");
		DiskStationMenu menu = (DiskStationMenu) station.createMenu(0, GameTests.serverPlayer(helper).getInventory(), GameTests.serverPlayer(helper));
		helper.assertValueEqual(menu.outcome(), DiskStationBlockEntity.Outcome.NO_POWER, "it says why");
		helper.succeed();
	}

	@GameTest
	public void itsGuiButtonsAreItsActions(GameTestHelper helper) {
		DiskStationBlockEntity station = station(helper, true);
		var player = GameTests.serverPlayer(helper);
		DiskStationMenu menu = (DiskStationMenu) station.createMenu(0, player.getInventory(), player);
		menu.clickMenuButton(player, DiskStationMenu.ACTIONS.indexOf("format"));
		helper.assertValueEqual(menu.outcome(), DiskStationBlockEntity.Outcome.DONE, "formatted");
		helper.assertValueEqual(files(folder(helper, station, DiskStationBlockEntity.TARGET)), List.of(), "empty");
		menu.clickMenuButton(player, DiskStationMenu.ACTIONS.indexOf("clone"));
		helper.assertValueEqual(menu.outcome(), DiskStationBlockEntity.Outcome.NO_SOURCE, "no source to clone");
		menu.removed(player); // closing it leaves its disks in it
		helper.assertTrue(station.cards().getItem(DiskStationBlockEntity.TARGET).is(ModItems.TIER1_HARD_DISK), "still in it");
		helper.succeed();
	}

	/**
	 * A button its screen doesn't have (a modified client's packet: untrusted) is ignored, and
	 * logged: nothing done, its last outcome as it was, no failure for any program.
	 */
	@GameTest
	public void aButtonItsScreenDoesntHaveChangesNothing(GameTestHelper helper) {
		DiskStationBlockEntity station = station(helper, true);
		var player = GameTests.serverPlayer(helper);
		DiskStationMenu menu = (DiskStationMenu) station.createMenu(0, player.getInventory(), player);
		Path folder = folder(helper, station, DiskStationBlockEntity.TARGET);
		List<String> before = files(folder);
		for (int id : new int[] {-1, DiskStationMenu.ACTIONS.size(), Integer.MAX_VALUE}) {
			helper.assertTrue(!menu.clickMenuButton(player, id), "no button " + id);
		}
		helper.assertTrue(menu.outcome() == DiskStationBlockEntity.Outcome.NONE, "its outcome as it was: " + menu.outcome());
		helper.assertValueEqual(files(folder), before, "its disk untouched");
		helper.succeed();
	}

	@GameTest(maxTicks = 100)
	public void aWiredComputerHasItAndItsDisksOnItsBusTheSourceOnlyRead(GameTestHelper helper) {
		CaseBlockEntity computer = onABus(helper, true);
		helper.succeedWhen(() -> onItsBus(helper, computer));
	}

	@GameTest(maxTicks = 100)
	public void aComputerItTouchesHasItOnItsBusWithoutACable(GameTestHelper helper) {
		CaseBlockEntity computer = onABus(helper, false);
		helper.succeedWhen(() -> onItsBus(helper, computer));
	}

	@GameTest(maxTicks = 100)
	public void disconnectedItsDisksAreOffTheBusToo(GameTestHelper helper) {
		CaseBlockEntity computer = onABus(helper, true);
		DiskStationBlockEntity station = helper.getBlockEntity(POS, DiskStationBlockEntity.class);
		boolean[] disconnected = {false};
		helper.onEachTick(() -> {
			if (!disconnected[0] && computer.machine().board().bus().devices().contains(station.device())) {
				disconnected[0] = true; // on its bus: now the player disconnects it (the bus order panel's switch)
				computer.setConnected(com.payonel.modularcomputers.machine.Motherboard.id(station.id()), false);
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(disconnected[0], "on its bus first");
			var devices = computer.machine().board().bus().devices();
			helper.assertTrue(!devices.contains(station.device()), "the station off its bus");
			helper.assertTrue(!devices.contains(station.disk(DiskStationBlockEntity.TARGET)), "its disk too");
			helper.assertTrue(!devices.contains(station.disk(DiskStationBlockEntity.SOURCE)), "and its source");
		});
	}

	/** A running computer two blocks west with a cable between, or right against it, pressed on: what it has on its bus is the test's. */
	private static CaseBlockEntity onABus(GameTestHelper helper, boolean cabled) {
		DiskStationBlockEntity station = station(helper, false);
		station.cards().setItem(DiskStationBlockEntity.SOURCE, new ItemStack(ModItems.TIER1_HARD_DISK));
		BlockPos casePos = cabled ? POS.west(2) : POS.west();
		helper.setBlock(casePos, ModBlocks.TIER3_CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.SOUTH));
		CaseBlockEntity computer = helper.getBlockEntity(casePos, CaseBlockEntity.class);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU));
		computer.parts().setItem(CaseMenu.RAM_SLOTS, new ItemStack(ModItems.TIER3_RAM));
		computer.parts().setItem(CaseMenu.EEPROM_SLOT, new ItemStack(ModItems.EEPROM));
		computer.parts().setItem(CaseMenu.UPS_SLOT, ModItems.TIER1_BATTERY.charged());
		TestPrograms.flash(computer, board -> {
			while (true) {
				board.waitForInterrupt(WAIT_SECONDS);
			}
		});
		if (cabled) {
			BlockPos cable = helper.absolutePos(POS.west());
			helper.getLevel().setBlock(cable, CableBlock.withConnections(helper.getLevel(), cable, ModBlocks.CABLE.defaultBlockState()), Block.UPDATE_ALL);
		}
		computer.pressPower();
		return computer;
	}

	/** The station and both its disks on the computer's bus, powered. */
	private static void onItsBus(GameTestHelper helper, CaseBlockEntity computer) {
		DiskStationBlockEntity station = helper.getBlockEntity(POS, DiskStationBlockEntity.class);
		var devices = computer.machine().board().bus().devices();
		helper.assertTrue(devices.contains(station.device()), "the station on its bus");
		helper.assertTrue(devices.contains(station.disk(DiskStationBlockEntity.TARGET)), "its disk");
		helper.assertTrue(devices.contains(station.disk(DiskStationBlockEntity.SOURCE)), "its source");
		helper.assertTrue(station.disk(DiskStationBlockEntity.SOURCE).isReadOnly(), "only read");
		helper.assertTrue(station.device().power().powered(), "powered by the bus");
	}

	@GameTest
	public void craftingItUsesItsDiskUpAndTheDisksFilesGo(GameTestHelper helper) throws Exception {
		ItemStack used = new ItemStack(ModItems.TIER1_HARD_DISK);
		UUID serial = UUID.randomUUID();
		used.set(ModComponents.SERIAL, serial);
		Path folder = CaseBlockEntity.diskFolder(helper.getLevel().getServer(), serial);
		Files.createDirectories(folder);
		Files.writeString(folder.resolve("notes.txt"), "old");
		List<ItemStack> cells = new ArrayList<>();
		for (String row : List.of("QQQ", "mhm", "FPF")) {
			for (char cell : row.toCharArray()) {
				cells.add(switch (cell) {
					case 'Q' -> new ItemStack(ModItems.CHIP);
					case 'm' -> new ItemStack(net.minecraft.world.item.Items.EMERALD);
					case 'h' -> used;
					case 'F' -> new ItemStack(net.minecraft.world.item.Items.IRON_BLOCK);
					default -> new ItemStack(net.minecraft.world.item.Items.PISTON);
				});
			}
		}
		CraftingInput input = CraftingInput.of(3, 3, cells);
		ItemStack made = helper.getLevel().recipeAccess().getRecipeFor(RecipeType.CRAFTING, input, helper.getLevel())
			.map(recipe -> recipe.value().assemble(input)).orElse(ItemStack.EMPTY);
		helper.assertTrue(made.is(ModBlocks.DISK_STATION.asItem()), "a Disk Station");
		helper.assertTrue(Files.exists(folder), "a preview of the craft deletes nothing");
		made.getItem().onCraftedBy(made, GameTests.serverPlayer(helper)); // the player takes it
		helper.assertTrue(!Files.exists(folder), "the disk it used lost its files");
		helper.assertTrue(!made.has(ModComponents.WIPED), "and it carries nothing of them");
		helper.succeed();
	}
}
