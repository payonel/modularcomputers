package com.payonel.modularcomputers.block;

import com.payonel.modularcomputers.bus.Label;
import com.payonel.modularcomputers.item.ModComponents;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * A block's own name, as a named chest has one: its item's while it's an item (an anvil's), its window's
 * title, and its device's label, all one thing with one home, here while it's placed.
 */
final class BlockName {
	/** Its key in the block's save, the game's own (a chest's). */
	private static final String SAVED = "CustomName";

	private final BlockEntity block;
	/** Null: none of its own. */
	private Component name;

	BlockName(BlockEntity block) {
		this.block = block;
	}

	/** Its own name, or null. */
	Component own() {
		return name;
	}

	/** What to call it: its own name, or its kind's. */
	Component shown() {
		return name != null ? name : block.getBlockState().getBlock().getName();
	}

	/** It as its device's label: what a program sets is the block's name, seen by players. */
	Label label() {
		return ModComponents.labelIn(() -> name, given -> {
			name = given;
			changed(block);
		});
	}

	/** A label on {@code block}, or on something in it, changed: it's saved, and players' games hear. */
	static void changed(BlockEntity block) {
		ChunkMarks.changed(block.getLevel(), block.getBlockPos());
		if (block.getLevel() != null) {
			block.getLevel().sendBlockUpdated(block.getBlockPos(), block.getBlockState(), block.getBlockState(), Block.UPDATE_CLIENTS);
		}
	}

	void collect(DataComponentMap.Builder components) {
		components.set(DataComponents.CUSTOM_NAME, name);
	}

	void apply(DataComponentGetter components) {
		name = components.get(DataComponents.CUSTOM_NAME);
	}

	void save(ValueOutput output) {
		output.storeNullable(SAVED, ComponentSerialization.CODEC, name);
	}

	void load(ValueInput input) {
		name = input.read(SAVED, ComponentSerialization.CODEC).orElse(null);
	}

	static void discard(ValueOutput output) {
		output.discard(SAVED);
	}
}
