package com.payonel.modularcomputers.block;

import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.component.DataComponentMap;
import com.payonel.modularcomputers.item.ModComponents;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.sound.ModSounds;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.Containers;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * A block on the network with card slots inside: the screen, the expansion hub, the robotic
 * piston. Each has a <em>radio slot</em>, the only slot that takes a Bluetooth
 * card. The card is its radio: other cards can link to this block's board. When the card itself
 * links somewhere, the block is paired with that board (a computer, or a hub): only the
 * computers that have that board see it (see {@link Bluetooth#pairedTo}), though it still
 * passes the cable on. An unlinked radio leaves it shared.
 * <p>
 * It has its own id, so computers can tell which one it is (for the bus order) wherever it is.
 * Its cards are saved and synced to clients, drop when it's broken, and make the card sounds
 * going in and out. A change tells computers to look along their cables again.
 */
public abstract class CardHolderBlockEntity extends BlockEntity implements MenuProvider, Bluetooth.Holder {
	private static final String ID = "holder_id"; // not "id": that is the block entity type

	private final Slots cards;
	private final ItemStack[] last;
	private UUID id = UUID.randomUUID();

	protected CardHolderBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, int slots) {
		super(type, pos, state);
		cards = new Slots(slots);
		last = new ItemStack[slots];
	}

	/** Which block this is, to the computers it's wired to. */
	public UUID id() {
		return id;
	}

	/** Its board's id, which Bluetooth cards link to: the block's own id. */
	@Override
	public UUID boardId() {
		return id;
	}

	public Container cards() {
		return cards;
	}

	/** The slot for its Bluetooth card: its radio. */
	public abstract int radioSlot();

	/** Whether a slot takes this item: the radio slot only a Bluetooth card, the others any card but one. */
	public boolean accepts(int slot, ItemStack stack) {
		return accepts(slot, radioSlot(), stack);
	}

	/** The rule, for the block and its menu alike. */
	public static boolean accepts(int slot, int radioSlot, ItemStack stack) {
		boolean bluetooth = stack.is(ModItems.BLUETOOTH_CARD);
		return slot == radioSlot ? bluetooth : !bluetooth && ModItems.cardKind(stack).isPresent();
	}

	/** The Bluetooth card in the radio slot, or empty: no radio. */
	public ItemStack radioCard() {
		ItemStack card = cards.getItem(radioSlot());
		return card.is(ModItems.BLUETOOTH_CARD) ? card : ItemStack.EMPTY;
	}

	/** Paired: its radio links to a board. Unpaired, it's shared by every computer that reaches it. */
	public boolean isPaired() {
		return radioCard().has(ModComponents.BLUETOOTH_LINK);
	}

	/** Whether what goes in a slot gets a serial number (its identity from now on): every slot's but the radio's. */
	protected boolean stamps(int slot) {
		return slot != radioSlot();
	}

	/** The sound of a slot's item going in or out: a card's. */
	protected net.minecraft.sounds.SoundEvent sound(int slot, boolean inserted) {
		return inserted ? ModSounds.CARD_INSERT : ModSounds.CARD_REMOVE;
	}

	/** The cards changed: rebuild whatever they make. Runs on both sides, and after loading. */
	protected void cardsChanged() {
	}

	/** Its radio, if it has one. */
	@Override
	public List<ItemStack> bluetoothCards() {
		return radioCard().isEmpty() ? List.of() : List.of(radioCard());
	}

	private void updateBluetooth() {
		if (level != null) {
			Bluetooth.update(level, worldPosition, id, bluetoothCards(), isPaired() ? radioCard() : null);
		}
	}

	@Override
	public void setLevel(Level level) {
		super.setLevel(level);
		updateBluetooth();
	}

	@Override
	public void setRemoved() {
		super.setRemoved();
		if (level != null) {
			Bluetooth.remove(level, worldPosition);
		}
	}

	@Override
	public void clearRemoved() {
		super.clearRemoved();
		updateBluetooth();
	}

	/** Its name, and its device's label. */
	protected final BlockName name = new BlockName(this);

	@Override
	public Component getDisplayName() {
		return name.shown();
	}

	/**
	 * What a device of this block is called on a bus: {@code key}, its id's address. A card's or a disk's in it is
	 * its item's name, the block's own the block's; null for one that's in it no more.
	 */
	public Component nameOf(String key) {
		for (ItemStack card : cards.getItems()) {
			UUID serial = card.get(ModComponents.SERIAL);
			if (serial != null && com.payonel.modularcomputers.machine.Motherboard.id(serial).equals(key)) {
				return card.getHoverName();
			}
		}
		return com.payonel.modularcomputers.machine.Motherboard.id(id).equals(key) ? name.shown() : null;
	}


	private void onCardsChanged() {
		cardsChanged();
		updateBluetooth();
		setChanged();
		if (level == null || level.isClientSide()) {
			return;
		}
		for (int slot = 0; slot < cards.getContainerSize(); slot++) {
			ItemStack card = cards.getItem(slot);
			if (stamps(slot) && !card.isEmpty()) {
				ModComponents.serial(card); // its identity from now on, whatever slot it's in
			}
		}
		for (int slot = 0; slot < last.length; slot++) {
			boolean had = last[slot] != null && !last[slot].isEmpty();
			boolean has = !cards.getItem(slot).isEmpty();
			if (has != had) {
				level.playSound(null, worldPosition, sound(slot, has), SoundSource.BLOCKS, 0.8f, 1.0f);
			}
		}
		remember();
		Cabling.changed();
		level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
	}

	private void remember() {
		for (int slot = 0; slot < last.length; slot++) {
			last[slot] = cards.getItem(slot).copy();
		}
	}

	/*
	 * Broken, it drops as one item that keeps its cards and its id (user, 2026-10-12), like a
	 * shulker box: the loot table copies these components onto the item, and placing it puts
	 * them back. Its cards don't spill.
	 */
	@Override
	protected void collectImplicitComponents(DataComponentMap.Builder components) {
		super.collectImplicitComponents(components);
		if (cards.getItems().stream().anyMatch(stack -> !stack.isEmpty())) {
			components.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(cards.getItems()));
		}
		components.set(ModComponents.SERIAL, id);
		name.collect(components);
	}

	@Override
	protected void applyImplicitComponents(DataComponentGetter components) {
		super.applyImplicitComponents(components);
		UUID serial = components.get(ModComponents.SERIAL);
		if (serial != null) {
			id = serial;
		}
		name.apply(components);
		cards.getItems().clear();
		components.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).copyInto(cards.getItems());
		cardsChanged();
		updateBluetooth();
		remember(); // placing isn't inserting: no sounds
	}

	@Override
	public void removeComponentsFromTag(ValueOutput output) {
		super.removeComponentsFromTag(output);
		output.discard(ID);
		BlockName.discard(output);
		output.discard("Items");
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.store(ID, UUIDUtil.CODEC, id);
		name.save(output);
		ContainerHelper.saveAllItems(output, cards.getItems());
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		input.read(ID, UUIDUtil.CODEC).ifPresent(saved -> id = saved);
		name.load(input);
		cards.getItems().clear(); // not clearContent(): that would fire change handling mid-load
		ContainerHelper.loadAllItems(input, cards.getItems());
		cardsChanged();
		updateBluetooth(); // a client's copy after a sync; on the server the level isn't set yet
		remember(); // loading isn't inserting: no sounds
	}

	@Override
	public Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}

	@Override
	public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
		return saveWithoutMetadata(registries);
	}

	/** The card slots: one card each. */
	private final class Slots extends SimpleContainer {
		Slots(int size) {
			super(size);
		}

		@Override
		public void setChanged() {
			super.setChanged();
			onCardsChanged();
		}

		@Override
		public int getMaxStackSize() {
			return 1;
		}

		@Override
		public boolean canPlaceItem(int slot, ItemStack stack) {
			return accepts(slot, stack);
		}

		@Override
		public boolean stillValid(Player player) {
			return Container.stillValidBlockEntity(CardHolderBlockEntity.this, player);
		}
	}
}
