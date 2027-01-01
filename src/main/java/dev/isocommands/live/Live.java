package dev.isocommands.live;

import com.mojang.brigadier.CommandDispatcher;
import dev.isocommands.Core;
import dev.isocommands.LivePart;
import java.io.IOException;
import java.nio.file.Files;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/** Everything in this package is replaced as a whole by a live update. */
public final class Live implements LivePart {
	public static Config config = new Config();

	@Override
	public void start() {
		config = Config.load();
		try {
			Files.createDirectories(Schematic.FOLDER);
		} catch (IOException e) {
			Core.LOGGER.error("Could not create {}", Schematic.FOLDER, e);
		}
	}

	@Override
	public void stop() {
		Orbital.clear();
		Paster.clear();
		Stasis.clear();
	}

	@Override
	public boolean busy() {
		return Orbital.busy() || Paster.busy();
	}

	@Override
	public String register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext registries) {
		return Commands.register(dispatcher, registries);
	}

	@Override
	public void tick(MinecraftServer server) {
		Orbital.tick(server);
		Paster.tick(server);
		Stasis.tick(server);
	}

	@Override
	public void joined(ServerPlayer player, MinecraftServer server) {
		claim(player, server);
		if (isAllowed(player)) Commands.restoreFly(player);
	}

	@Override
	public void respawned(ServerPlayer player) {
		if (isAllowed(player)) Commands.restoreFly(player);
	}

	@Override
	public void died(ServerPlayer player) {
		if (isAllowed(player)) Commands.back = Location.of(player);
	}

	/** For anyone else the special rod and pearl are just a fishing rod and a pearl. */
	@Override
	public boolean useItem(ServerPlayer player, ItemStack stack) {
		return isAllowed(player) && (config.allowOrbital && Orbital.use(player, stack) || Stasis.use(player, stack));
	}

	@Override
	public boolean holdsLinkedTotem(ServerPlayer player) {
		return Stasis.holdsLinkedTotem(player);
	}

	@Override
	public void totemPopped(ServerPlayer player) {
		Stasis.popped(player);
	}

	@Override
	public void droppingAll(Inventory inventory) {
		BoostedItems.normalizeAll(inventory);
	}

	/** Locks the config to the account's UUID, so a later name change can't hand the commands to someone else. */
	private static void claim(ServerPlayer player, MinecraftServer server) {
		if (!config.uuid.isBlank() || config.username.isBlank() || !accountsAreVerified(server)) return;
		if (!player.getGameProfile().name().equalsIgnoreCase(config.username.trim())) return;
		config.uuid = player.getUUID().toString();
		config.save();
		server.getCommands().sendCommands(player);
	}

	public static boolean isAllowed(ServerPlayer player) {
		if (player == null) return false;
		MinecraftServer server = player.level().getServer();
		// In singleplayer, whoever opened the world. Always false on a dedicated server.
		if (server.isSingleplayerOwner(player.nameAndId())) return true;
		return accountsAreVerified(server) && player.getUUID().toString().equalsIgnoreCase(config.uuid.trim());
	}

	private static boolean accountsAreVerified(MinecraftServer server) {
		return server.usesAuthentication() || config.allowOfflineMode;
	}
}
