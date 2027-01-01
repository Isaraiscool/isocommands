package dev.isocommands.test;

import dev.isocommands.live.Config;
import dev.isocommands.live.Live;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

/** Uses real deadly hits, so the whole totem path runs. */
public class StasisTest {
	private static void check(boolean ok, String what) {
		if (!ok) throw new IllegalStateException("FAILED: " + what);
	}

	private static ItemStack take(ServerPlayer player, net.minecraft.world.item.Item item) {
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			ItemStack stack = player.getInventory().getItem(slot);
			if (stack.is(item)) {
				player.getInventory().setItem(slot, ItemStack.EMPTY);
				return stack;
			}
		}
		throw new IllegalStateException("FAILED: no " + item);
	}

	private static void kill(ServerPlayer player) {
		player.hurtServer(player.level(), player.damageSources().generic(), 1000);
	}

	@GameTest(maxTicks = 9000)
	public void stasis(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		player.setGameMode(GameType.SURVIVAL);
		Vec3 spot = helper.absoluteVec(new Vec3(1, 2, 1));
		Vec3 far = spot.add(40, 0, 0);
		ItemStack[] linked = new ItemStack[2];

		helper.startSequence().thenWaitUntil(() -> helper.assertTrue(OrbitalTest.done, "orbital test first"))
				.thenWaitUntil(() -> helper.assertTrue(player.connection.hasClientLoaded(), "player loaded"))
				.thenExecute(() -> {
					Live.config = new Config();
					Live.config.allowOfflineMode = true;
					Live.config.requireClientMod = false;
					Live.config.uuid = player.getUUID().toString();
					var node = player.level().getServer().getCommands().getDispatcher().getRoot().getChild("i").getChild("stasis");
					check(node.canUse(player.createCommandSourceStack()), "on by default");
					Live.config.allowStasis = false;
					check(!node.canUse(player.createCommandSourceStack()), "can be turned off");
					Live.config.allowStasis = true;
					player.getInventory().clearContent();
					try {
						player.level().getServer().getCommands().getDispatcher().execute("i stasis", player.createCommandSourceStack());
					} catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
						throw new IllegalStateException(e);
					}
					ItemStack pearl = take(player, Items.ENDER_PEARL);
					linked[0] = take(player, Items.TOTEM_OF_UNDYING);

					player.setPos(spot);
					player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.ENDER_PEARL));
					check(UseItemCallback.EVENT.invoker().interact(player, player.level(), InteractionHand.MAIN_HAND) == InteractionResult.PASS,
							"normal pearls still throw");
					player.setItemInHand(InteractionHand.MAIN_HAND, pearl);
					UseItemCallback.EVENT.invoker().interact(player, player.level(), InteractionHand.MAIN_HAND);
					check(Live.config.stasis != null && pearl.getCount() == 1, "pearl sets the spot and is kept");

					player.setPos(far);
					player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
					player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
					kill(player);
					check(player.isAlive() && player.getOffhandItem().isEmpty(), "normal totem pops");
				}).thenIdle(25).thenExecute(() -> {
					check(player.position().distanceTo(spot) > 30, "normal totem does not teleport");
					player.setItemInHand(InteractionHand.OFF_HAND, linked[0].copy());
					kill(player);
					check(player.isAlive() && player.getOffhandItem().isEmpty(), "linked totem pops");
				}).thenIdle(25).thenExecute(() -> {
					check(player.position().distanceTo(spot) < 3, "linked totem pulls back, at " + player.position());
					player.getInventory().clearContent();
					try {
						player.level().getServer().getCommands().getDispatcher().execute("i neverdie", player.createCommandSourceStack());
					} catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
						throw new IllegalStateException(e);
					}
					linked[1] = take(player, Items.TOTEM_OF_UNDYING);
					player.setItemInHand(InteractionHand.OFF_HAND, linked[1].copy());
				}).thenIdle(25).thenExecute(() -> {
					kill(player);
					check(player.isAlive() && ItemStack.matches(player.getOffhandItem(), linked[1]), "never dying totem stays");
				}).thenIdle(25).thenExecute(() -> {
					kill(player);
					check(player.isAlive() && ItemStack.matches(player.getOffhandItem(), linked[1]), "and works again");
				}).thenIdle(25).thenExecute(() -> { // a second hit right away would be ignored
					Live.config.uuid = "";
					player.setPos(far);
					player.setItemInHand(InteractionHand.OFF_HAND, linked[1].copy());
					kill(player);
					check(player.isAlive() && player.getOffhandItem().isEmpty(), "never dying is a normal totem for anyone else");
				}).thenIdle(25).thenExecute(() -> {
					player.setItemInHand(InteractionHand.OFF_HAND, linked[0].copy());
					kill(player);
				}).thenIdle(25).thenExecute(() -> {
					check(player.isAlive() && player.position().distanceTo(spot) > 30, "for anyone else it is a normal totem");
					player.level().getServer().getPlayerList().remove(player);
				}).thenExecute(() -> OrbitalTest.finished++).thenSucceed();
	}
}
