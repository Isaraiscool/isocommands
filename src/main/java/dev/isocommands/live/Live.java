package dev.isocommands.live;

import com.mojang.brigadier.CommandDispatcher;
import dev.isocommands.ClientCheck;
import dev.isocommands.Core;
import dev.isocommands.LivePart;
import java.io.IOException;
import java.nio.file.Files;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/** Everything in this package is replaced as a whole by a live update. */
public final class Live implements LivePart {
	public static Config config = new Config();
	private boolean pardoned;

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
		Nulls.clear();
		pardoned = false;
	}

	@Override
	public boolean busy() {
		return Orbital.busy() || Paster.busy() || Nulls.busy();
	}

	@Override
	public String register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext registries) {
		return Commands.register(dispatcher, registries);
	}

	@Override
	public void tick(MinecraftServer server) {
		if (!pardoned) { // the first tick after a server start or a live update
			pardoned = true;
			Pardon.always(server);
		}
		Orbital.tick(server);
		Paster.tick(server);
		Stasis.tick(server);
		Nulls.tick(server);
	}

	@Override
	public void joined(ServerPlayer player, MinecraftServer server) {
		claim(player, server);
		if (isAllowed(player)) Commands.restoreFly(player);
	}

	@Override
	public void clientModFound(ServerPlayer player) {
		if (!isAllowed(player)) return;
		player.level().getServer().getCommands().sendCommands(player);
		Commands.restoreFly(player);
	}

	@Override
	public void respawned(ServerPlayer player) {
		if (isAllowed(player)) Commands.restoreFly(player);
	}

	@Override
	public void died(ServerPlayer player) {
		if (isAllowed(player)) Commands.BACK.put(player.getUUID(), Location.of(player));
	}

	/** For anyone else the special rod and pearl are just a fishing rod and a pearl. */
	@Override
	public boolean useItem(ServerPlayer player, ItemStack stack) {
		return isAllowed(player) && (config.allowOrbital && Orbital.use(player, stack) || Stasis.use(player, stack) || Nulls.use(player, stack));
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

	@Override
	public void entityLoaded(Entity entity) {
		Nulls.loaded(entity);
	}

	@Override
	public boolean allowDamage(LivingEntity victim, Entity attacker) {
		return Nulls.allowDamage(victim, attacker);
	}

	@Override
	public boolean allowDeath(LivingEntity entity) {
		return Nulls.allowDeath(entity);
	}

	/** Locks each name to the account's UUID, so a later name change can't hand the commands to someone else. */
	private static void claim(ServerPlayer player, MinecraftServer server) {
		if (!accountsAreVerified(server)) return;
		String name = player.getGameProfile().name();
		String uuid = player.getUUID().toString();
		boolean claimed = false;
		if (config.uuid.isBlank() && name.equalsIgnoreCase(config.username.trim())) {
			config.uuid = uuid;
			claimed = true;
		}
		for (Config.Friend friend : config.whitelist) {
			if (friend.uuid.isBlank() && name.equalsIgnoreCase(friend.name.trim())) {
				friend.uuid = uuid;
				claimed = true;
			}
		}
		if (!claimed) return;
		config.save();
		server.getCommands().sendCommands(player);
	}

	/** The main player, or someone on the whitelist. */
	public static boolean isAllowed(ServerPlayer player) {
		return isMain(player) || friend(player) != null;
	}

	public static boolean isMain(ServerPlayer player) {
		if (player == null) return false;
		MinecraftServer server = player.level().getServer();
		// In singleplayer, whoever opened the world. Always false on a dedicated server.
		if (server.isSingleplayerOwner(player.nameAndId())) return true;
		return mayUse(player, server) && player.getUUID().toString().equalsIgnoreCase(config.uuid.trim());
	}

	private static Config.Friend friend(ServerPlayer player) {
		if (player == null || !mayUse(player, player.level().getServer())) return null;
		String uuid = player.getUUID().toString();
		for (Config.Friend friend : config.whitelist) {
			if (uuid.equalsIgnoreCase(friend.uuid.trim())) return friend;
		}
		return null;
	}

	static Location home(ServerPlayer player) {
		if (isMain(player)) return config.home;
		Config.Friend friend = friend(player);
		return friend == null ? null : friend.home;
	}

	static void setHome(ServerPlayer player) {
		if (isMain(player)) config.home = Location.of(player);
		else friend(player).home = Location.of(player);
		config.save();
	}

	static Location stasis(ServerPlayer player) {
		if (isMain(player)) return config.stasis;
		Config.Friend friend = friend(player);
		return friend == null ? null : friend.stasis;
	}

	static void setStasis(ServerPlayer player) {
		if (isMain(player)) config.stasis = Location.of(player);
		else friend(player).stasis = Location.of(player);
		config.save();
	}

	static String addFriend(MinecraftServer server, String name) {
		if (!name.matches("[\\w.-]{1,32}")) return "That isn't a Minecraft name";
		if (config.whitelist.stream().anyMatch(friend -> friend.name.equalsIgnoreCase(name))) return name + " is already on the list";
		Config.Friend friend = new Config.Friend();
		friend.name = name;
		config.whitelist.add(friend);
		config.save();
		ServerPlayer online = server.getPlayerList().getPlayerByName(name);
		if (online != null) claim(online, server);
		return "Added " + name;
	}

	static String removeFriend(MinecraftServer server, String name) {
		ServerPlayer online = server.getPlayerList().getPlayers().stream().filter(player -> {
			Config.Friend friend = friend(player);
			return friend != null && friend.name.equalsIgnoreCase(name);
		}).findFirst().orElse(null);
		if (!config.whitelist.removeIf(friend -> friend.name.equalsIgnoreCase(name))) return name + " isn't on the list";
		config.save();
		if (online != null && !isAllowed(online)) {
			Commands.stopFly(online);
			server.getCommands().sendCommands(online);
		}
		return "Removed " + name;
	}

	private static boolean mayUse(ServerPlayer player, MinecraftServer server) {
		return accountsAreVerified(server) && (!config.requireClientMod || ClientCheck.has(player));
	}

	private static boolean accountsAreVerified(MinecraftServer server) {
		return server.usesAuthentication() || config.allowOfflineMode;
	}
}
