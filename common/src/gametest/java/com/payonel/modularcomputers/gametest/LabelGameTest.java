package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.block.CardHolderBlockEntity;
import com.payonel.modularcomputers.block.CaseBlockEntity;
import com.payonel.modularcomputers.block.ModBlocks;
import com.payonel.modularcomputers.block.PhotomaskBlockEntity;
import com.payonel.modularcomputers.block.ScreenBlockEntity;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.Label;
import com.payonel.modularcomputers.entity.BotGolem;
import com.payonel.modularcomputers.item.ClearIdRecipe;
import com.payonel.modularcomputers.item.ModComponents;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.menu.CaseMenu;
import com.payonel.modularcomputers.runtime.Arguments;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;

/** A device's label is the game's own name of what it is, one thing (the user's, 2027-01-02): an item's, a block's, a robot's. */
public class LabelGameTest {
	private static final BlockPos POS = new BlockPos(1, 1, 1);

	private static void same(GameTestHelper helper, Object got, Object expected, String what) {
		helper.assertTrue(Objects.equals(got, expected), what + ": " + got + ", not " + expected);
	}

	/** {@code stack} as an anvil gives it, named {@code name}. */
	private static ItemStack anvil(GameTestHelper helper, ItemStack stack, String name) {
		ServerPlayer player = GameTests.serverPlayer(helper);
		AnvilMenu anvil = new AnvilMenu(0, player.getInventory());
		anvil.getSlot(AnvilMenu.INPUT_SLOT).set(stack);
		anvil.setItemName(name);
		return anvil.getSlot(AnvilMenu.RESULT_SLOT).getItem().copy();
	}

	private static CaseBlockEntity computer(GameTestHelper helper) {
		helper.setBlock(POS, ModBlocks.TIER3_CASE);
		CaseBlockEntity computer = helper.getBlockEntity(POS, CaseBlockEntity.class);
		computer.parts().setItem(CaseMenu.CPU_SLOT, new ItemStack(ModItems.TIER3_CPU)); // (no CPU, no bus)
		return computer;
	}

	@GameTest
	public void anAnvilsNameIsAPartsLabelAndALabelSetIsItsItemsName(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper);
		ItemStack named = anvil(helper, new ItemStack(ModItems.TIER1_HARD_DISK), "backups");
		same(helper, named.getHoverName().getString(), "backups", "the anvil's");
		helper.assertTrue(com.payonel.modularcomputers.hint.Hint.of(named, false).stream().anyMatch(line -> line instanceof com.payonel.modularcomputers.hint.Hint.Text text
			&& text.text().getString().equals(named.getItemName().getString())), "its tooltip says what it is, under its name");
		computer.parts().setItem(CaseMenu.SATA_SLOTS, named);
		Device disk = computer.machine().board().bus().device("sata:0").orElseThrow();
		same(helper, disk.label(), "backups", "its label");
		helper.assertTrue(disk.relabel("music"), "relabeled");
		ItemStack item = computer.parts().getItem(CaseMenu.SATA_SLOTS);
		same(helper, item.getHoverName(), Component.literal("music"), "the item's name, as an anvil writes one");
		same(helper, anvil(helper, item, "").getHoverName(), new ItemStack(ModItems.TIER1_HARD_DISK).getHoverName(), "an anvil takes it off");
		disk.relabel(null);
		helper.assertTrue(!computer.parts().getItem(CaseMenu.SATA_SLOTS).has(DataComponents.CUSTOM_NAME), "and so does a program");
		same(helper, disk.label(), null, "no label");
		helper.succeed();
	}

	/** A program's label is as long as an anvil's name may be. */
	@GameTest
	public void aLabelIsAsLongAsAnAnvilsName(GameTestHelper helper) {
		same(helper, Label.MAX, AnvilMenu.MAX_NAME_LENGTH, "the longest");
		helper.succeed();
	}

	@GameTest
	public void craftedAloneItsNameGoesWithItsId(GameTestHelper helper) {
		for (var item : List.of(ModItems.TIER1_HARD_DISK, ModItems.EEPROM, ModItems.REDSTONE_CARD)) {
			ItemStack stack = anvil(helper, new ItemStack(item), "mine");
			ModComponents.serial(stack);
			ItemStack cleared = ClearIdRecipe.INSTANCE.assemble(CraftingInput.of(1, 1, List.of(stack)));
			helper.assertTrue(!cleared.isEmpty() && ModComponents.label(cleared) == null, "a new one: " + cleared);
		}
		helper.succeed();
	}

	/** Every block that's a device: named as its item is, and what a program labels it is its item's name as it's broken. */
	@GameTest
	public void aBlocksNameIsItsDevicesLabel(GameTestHelper helper) {
		Map<Block, java.util.function.Function<BlockEntity, Device>> blocks = Map.of(
			ModBlocks.TIER1_SCREEN, entity -> ((ScreenBlockEntity) entity).terminal(),
			ModBlocks.TIER2_SCREEN, entity -> ((ScreenBlockEntity) entity).terminal(),
			ModBlocks.TIER3_SCREEN, entity -> ((ScreenBlockEntity) entity).terminal(),
			ModBlocks.ROBOTIC_PISTON, entity -> ((com.payonel.modularcomputers.block.RoboticPistonBlockEntity) entity).device(),
			ModBlocks.ROBOTIC_STICKY_PISTON, entity -> ((com.payonel.modularcomputers.block.RoboticPistonBlockEntity) entity).device(),
			ModBlocks.DISK_STATION, entity -> ((com.payonel.modularcomputers.block.DiskStationBlockEntity) entity).device(),
			ModBlocks.CHARGING_PAD, entity -> ((com.payonel.modularcomputers.block.ChargingPadBlockEntity) entity).device(),
			ModBlocks.PHOTOMASK, entity -> ((PhotomaskBlockEntity) entity).device());
		blocks.forEach((block, device) -> {
			String kind = block.getName().getString();
			helper.setBlock(POS, block);
			BlockEntity entity = helper.getBlockEntity(POS, BlockEntity.class);
			same(helper, device.apply(entity).label(), null, kind + " with no name");
			entity.applyComponentsFromItemStack(anvil(helper, new ItemStack(block), "lobby"));
			same(helper, device.apply(entity).label(), "lobby", kind + "'s label");
			Component title = entity instanceof CardHolderBlockEntity holder ? holder.getDisplayName() : ((PhotomaskBlockEntity) entity).getDisplayName();
			same(helper, title.getString(), "lobby", kind + "'s window");
			helper.assertTrue(device.apply(entity).relabel("attic"), kind + " relabeled");
			// Saved and loaded, it has it still; its name isn't left for its item's data twice.
			BlockEntity loaded = BlockEntity.loadStatic(entity.getBlockPos(), entity.getBlockState(), entity.saveWithFullMetadata(helper.getLevel().registryAccess()),
				helper.getLevel().registryAccess());
			same(helper, device.apply(loaded).label(), "attic", kind + " after a load");
			List<ItemStack> drops = Block.getDrops(entity.getBlockState(), helper.getLevel(), entity.getBlockPos(), entity);
			same(helper, drops.stream().map(ItemStack::getHoverName).map(Component::getString).toList(), List.of("attic"), kind + "'s item");
			helper.setBlock(POS, net.minecraft.world.level.block.Blocks.AIR);
		});
		helper.succeed();
	}

	/** A computer and a hub are no devices: an anvil's name of one is its window's, and goes with it. */
	@GameTest
	public void aNamedComputerKeepsItsName(GameTestHelper helper) {
		for (Block block : List.of(ModBlocks.TIER1_CASE, ModBlocks.TIER2_CASE, ModBlocks.TIER3_CASE, ModBlocks.EXPANSION_HUB)) {
			helper.setBlock(POS, block);
			BlockEntity entity = helper.getBlockEntity(POS, BlockEntity.class);
			entity.applyComponentsFromItemStack(anvil(helper, new ItemStack(block), "brain"));
			same(helper, ((net.minecraft.world.MenuProvider) entity).getDisplayName().getString(), "brain", "its window");
			List<ItemStack> drops = Block.getDrops(entity.getBlockState(), helper.getLevel(), entity.getBlockPos(), entity);
			same(helper, drops.stream().map(ItemStack::getHoverName).map(Component::getString).toList(), List.of("brain"), "its item");
			helper.setBlock(POS, net.minecraft.world.level.block.Blocks.AIR);
		}
		helper.succeed();
	}

	/** The bus order panel calls a cabled device by its label, a hub's card by its item's. */
	@GameTest(maxTicks = 100)
	public void theBusOrderShowsLabels(GameTestHelper helper) {
		CaseBlockEntity computer = computer(helper);
		helper.setBlock(POS.east(), ModBlocks.EXPANSION_HUB);
		var hub = helper.getBlockEntity(POS.east(), com.payonel.modularcomputers.block.ExpansionHubBlockEntity.class);
		hub.cards().setItem(0, anvil(helper, new ItemStack(ModItems.SOUND_CARD), "doorbell"));
		hub.cards().setItem(1, new ItemStack(ModItems.REDSTONE_CARD));
		helper.setBlock(POS.east(2), ModBlocks.CHARGING_PAD);
		var pad = helper.getBlockEntity(POS.east(2), com.payonel.modularcomputers.block.ChargingPadBlockEntity.class);
		pad.device().relabel("dock");
		helper.succeedWhen(() -> same(helper, computer.busEntries().stream().filter(com.payonel.modularcomputers.board.BoardAssembly.BusEntry::cabled)
			.map(entry -> entry.name().getString()).toList(), List.of("doorbell", "Redstone Card", "dock"), "its rows"));
	}

	/** A name tag labels a robot as it runs, and a program's label is its name, which its item takes. */
	@GameTest(maxTicks = 100)
	public void aNameTagIsARobotsLabel(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		same(helper, golem.robotics().label(), null, "none");
		ServerPlayer player = GameTests.serverPlayer(helper);
		player.setItemInHand(InteractionHand.MAIN_HAND, anvil(helper, new ItemStack(Items.NAME_TAG), "digger"));
		golem.interact(player, InteractionHand.MAIN_HAND, net.minecraft.world.phys.Vec3.ZERO);
		same(helper, golem.robotics().getLabel(new Arguments(List.of())).first(), "digger", "the tag's");
		golem.robotics().setLabel(new Arguments(List.of("hauler")));
		same(helper, golem.getCustomName(), Component.literal("hauler"), "its name");
		same(helper, golem.asItem().getHoverName().getString(), "hauler", "its item's");
		golem.robotics().setLabel(new Arguments(List.of()));
		helper.assertTrue(!golem.hasCustomName() && !golem.asItem().has(DataComponents.CUSTOM_NAME), "none again");
		helper.succeed();
	}
}
