package com.payonel.modularcomputers.item;

import static com.payonel.modularcomputers.ModularComputers.id;

import com.mojang.serialization.MapCodec;
import com.payonel.modularcomputers.power.BatteryCharge;
import com.payonel.modularcomputers.power.PowerUnits;
import com.payonel.modularcomputers.power.BatteryTier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

/**
 * Charging a battery in the crafting grid, the way tools are combined to repair them: the battery
 * and some glowing material, in any arrangement (a 2x2 is enough). Each material adds a share of
 * a full tier 1 battery; a tier 2 holds twice as much (by default), so the same material fills
 * half as much of it. A material the battery would be full without is never used up: there's no
 * recipe then, as for a full battery. Tier 3 never needs charging.
 */
public final class BatteryChargingRecipe extends CustomRecipe {
	/** What each glowing material adds, as a percentage of a full tier 1 battery. */
	public static final Map<Item, Integer> MATERIALS = materials();

	private static Map<Item, Integer> materials() {
		Map<Item, Integer> materials = new LinkedHashMap<>(); // most first, as the hint lists them
		materials.put(Items.SEA_LANTERN, 100);
		materials.put(Items.GLOWSTONE, 25);
		materials.put(Items.SHROOMLIGHT, 25);
		materials.put(Items.GLOW_INK_SAC, 10);
		materials.put(Items.GLOW_LICHEN, 5);
		return Collections.unmodifiableMap(materials);
	}

	/** The charge, in ticks, that this percentage of a full tier 1 adds. */
	public static long added(long percent) {
		return tier1Full() * percent / 100;
	}

	/** A full tier 1's charge; its default size if tier 1 is configured never to run out. */
	private static long tier1Full() {
		BatteryTier tier1 = BatteryTier.TIER_1;
		return tier1.infinite() ? Math.round(com.payonel.modularcomputers.config.Defaults.Power.Battery.Tier1.DURATION * PowerUnits.DAY) : tier1.capacity();
	}

	public static final BatteryChargingRecipe INSTANCE = new BatteryChargingRecipe();
	public static final RecipeSerializer<BatteryChargingRecipe> SERIALIZER = Registry.register(BuiltInRegistries.RECIPE_SERIALIZER,
		id("battery_charging"), new RecipeSerializer<>(MapCodec.unit(INSTANCE), StreamCodec.unit(INSTANCE)));

	private BatteryChargingRecipe() {
	}

	/** Forces the static registration above. */
	public static void init() {
	}

	@Override
	public boolean matches(CraftingInput input, Level level) {
		return !assemble(input).isEmpty();
	}

	@Override
	public ItemStack assemble(CraftingInput input) {
		ItemStack battery = ItemStack.EMPTY;
		long percent = 0;
		int least = Integer.MAX_VALUE; // what the material adding the least adds
		for (ItemStack stack : input.items()) {
			if (stack.isEmpty()) {
				continue;
			}
			if (stack.getItem() instanceof BatteryItem item && !item.tier().infinite() && battery.isEmpty()) {
				battery = stack;
			} else if (MATERIALS.containsKey(stack.getItem())) {
				int adds = MATERIALS.get(stack.getItem());
				percent += adds;
				least = Math.min(least, adds);
			} else {
				return ItemStack.EMPTY;
			}
		}
		if (battery.isEmpty() || percent == 0) {
			return ItemStack.EMPTY;
		}
		BatteryItem item = (BatteryItem) battery.getItem();
		BatteryCharge charge = BatteryItem.charge(battery);
		if (charge.units() + added(percent - least) >= item.tier().capacity()) { // (full without that one)
			return ItemStack.EMPTY;
		}
		ItemStack charged = battery.copyWithCount(1);
		long added = added(percent);
		charged.set(ModComponents.CHARGE, charge.charge(item.tier(), (int) Math.min(Integer.MAX_VALUE, added)));
		return charged;
	}

	@Override
	public RecipeSerializer<BatteryChargingRecipe> getSerializer() {
		return SERIALIZER;
	}
}
