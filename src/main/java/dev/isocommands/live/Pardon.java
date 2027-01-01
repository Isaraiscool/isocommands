package dev.isocommands.live;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.UserBanList;
import net.minecraft.server.players.UserBanListEntry;

/** Takes players off the normal ban list. IP bans and ban lists kept by other mods are not touched. */
public final class Pardon {
	static void always(MinecraftServer server) {
		if (Live.config.allowPardon) Live.config.alwaysPardon.forEach(name -> remove(server, name));
	}

	/** Says who made the ban and why, which shows what mod did it. */
	static String now(MinecraftServer server, String name) {
		UserBanListEntry ban = remove(server, name);
		return ban == null ? name + " isn't on the ban list"
				: "Pardoned " + name + ". Banned by " + ban.getSource() + ": " + ban.getReasonMessage().getString();
	}

	static String keep(MinecraftServer server, String name) {
		if (!name.matches("[\\w.-]{1,32}")) return "That isn't a Minecraft name";
		if (Live.config.alwaysPardon.stream().noneMatch(name::equalsIgnoreCase)) {
			Live.config.alwaysPardon.add(name);
			Live.config.save();
		}
		remove(server, name);
		return name + " is pardoned now and at every restart or update";
	}

	static String stop(String name) {
		if (!Live.config.alwaysPardon.removeIf(name::equalsIgnoreCase)) return name + " isn't pardoned automatically";
		Live.config.save();
		return name + " is no longer pardoned automatically";
	}

	private static UserBanListEntry remove(MinecraftServer server, String name) {
		UserBanList bans = server.getPlayerList().getBans();
		for (UserBanListEntry ban : bans.getEntries()) {
			if (!ban.getDisplayName().getString().equalsIgnoreCase(name.trim())) continue;
			bans.remove(ban);
			return ban;
		}
		return null;
	}
}
