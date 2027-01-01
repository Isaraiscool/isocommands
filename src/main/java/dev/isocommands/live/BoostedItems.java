package dev.isocommands.live;

import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

/** Remembers what /i changed on an item, so it can be undone when its owner dies and drops it. */
public final class BoostedItems {
	/** The item came from /i with special data: it goes back to a plain one. */
	private static final String SPECIAL = "iso_special";
	/** Enchantment id to the level it had before /i enchant. */
	private static final String ENCHANTS = "iso_enchants";

	static void markSpecial(ItemStack stack) {
		CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putBoolean(SPECIAL, true));
	}

	static void enchant(ItemStack stack, Holder<Enchantment> enchantment, int level) {
		EnchantmentHelper.updateEnchantments(stack, enchantments -> {
			int before = enchantments.getLevel(enchantment);
			CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
				CompoundTag levels = tag.getCompoundOrEmpty(ENCHANTS).copy();
				if (!levels.contains(enchantment.getRegisteredName())) levels.putInt(enchantment.getRegisteredName(), before);
				tag.put(ENCHANTS, levels);
			});
			enchantments.set(enchantment, level);
		});
	}

	public static void normalizeAll(Inventory inventory) {
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (!stack.isEmpty()) inventory.setItem(slot, normalize(stack));
		}
	}

	private static ItemStack normalize(ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (data == null) return stack;
		CompoundTag tag = data.copyTag();
		if (tag.contains(SPECIAL)) return new ItemStack(stack.getItem(), stack.getCount());
		if (!tag.contains(ENCHANTS)) return stack;

		CompoundTag levels = tag.getCompoundOrEmpty(ENCHANTS);
		EnchantmentHelper.updateEnchantments(stack, enchantments -> {
			for (Holder<Enchantment> enchantment : java.util.List.copyOf(enchantments.keySet())) {
				levels.getInt(enchantment.getRegisteredName()).ifPresent(level -> enchantments.set(enchantment, level));
			}
		});
		CustomData.update(DataComponents.CUSTOM_DATA, stack, current -> current.remove(ENCHANTS));
		return stack;
	}
}
