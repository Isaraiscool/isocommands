package dev.isocommands.live;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

/** The pearl saves a spot. When the linked totem pops, its owner is pulled back to that spot. */
public final class Stasis {
	private static final String TAG = "iso_stasis";
	private static final String NEVER = "iso_never";
	private static final List<ServerPlayer> PENDING = new ArrayList<>();
	/** The Totem of Never Dying the player is about to use up, and the hand it's in. */
	private static ItemStack kept = ItemStack.EMPTY;
	private static InteractionHand keptIn;

	static String giveItems(ServerPlayer player) {
		boolean fits = player.getInventory().add(item(Items.ENDER_PEARL, "Stasis Pearl"));
		fits &= player.getInventory().add(item(Items.TOTEM_OF_UNDYING, "Stasis Totem"));
		return fits ? "Right-click the pearl to set your spot, then hold the totem" : "Your inventory is full";
	}

	static String giveNeverDie(ServerPlayer player) {
		ItemStack totem = item(Items.TOTEM_OF_UNDYING, "Totem of Never Dying", NEVER);
		return player.getInventory().add(totem) ? "Hold it and it never runs out" : "Your inventory is full";
	}

	private static ItemStack item(Item type, String name) {
		return item(type, name, TAG);
	}

	private static ItemStack item(Item type, String name, String kind) {
		ItemStack stack = new ItemStack(type);
		CompoundTag tag = new CompoundTag();
		tag.putBoolean(kind, true);
		stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
		BoostedItems.markSpecial(stack);
		stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
		stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		return stack;
	}

	private static boolean isLinked(ItemStack stack) {
		return is(stack, TAG);
	}

	private static boolean is(ItemStack stack, String kind) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		return data != null && data.copyTag().contains(kind);
	}

	/** Returns false if this is an ordinary item, so it should behave normally. */
	static boolean use(ServerPlayer player, ItemStack stack) {
		if (!Live.config.allowStasis || !stack.is(Items.ENDER_PEARL) || !isLinked(stack)) return false;
		Live.setStasis(player);
		// The player's game already guessed that the pearl was thrown, so correct it.
		player.containerMenu.sendAllDataToRemote();
		player.sendSystemMessage(Component.literal("Stasis spot set"), true);
		return true;
	}

	/** Looks at the same totem the game is about to use: the first one, main hand before offhand. */
	public static boolean holdsLinkedTotem(ServerPlayer player) {
		kept = ItemStack.EMPTY;
		if (!Live.isAllowed(player)) return false;
		for (InteractionHand hand : InteractionHand.values()) {
			ItemStack stack = player.getItemInHand(hand);
			if (!stack.has(DataComponents.DEATH_PROTECTION)) continue;
			if (Live.config.allowNeverDie && is(stack, NEVER)) {
				kept = stack.copy();
				keptIn = hand;
				return true;
			}
			return Live.config.allowStasis && isLinked(stack);
		}
		return false;
	}

	/** Moving in the middle of a hit is unsafe, so wait for the end of this tick. */
	public static void popped(ServerPlayer player) {
		if (kept.isEmpty()) {
			PENDING.add(player);
			return;
		}
		player.setItemInHand(keptIn, kept);
		kept = ItemStack.EMPTY;
	}

	static void tick(MinecraftServer server) {
		if (PENDING.isEmpty()) return;
		List<ServerPlayer> players = List.copyOf(PENDING);
		PENDING.clear();
		players.forEach(Stasis::pullBack);
	}

	private static void pullBack(ServerPlayer player) {
		if (!player.isAlive() || player.hasDisconnected()) return;
		String reply = "No stasis spot set";
		Location spot = Live.stasis(player);
		if (spot != null) {
			player.stopRiding();
			reply = spot.send(player) ? "Pulled back by your pearl" : "Couldn't reach your stasis spot";
			player.resetFallDistance();
		}
		player.sendSystemMessage(Component.literal(reply), true);
	}

	static void clear() {
		PENDING.clear();
	}
}
