package dev.isocommands.live;

import dev.isocommands.Core;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.fabricmc.loader.api.FabricLoader;

/** Stored in config/isocommands.json. */
public final class Config {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("isocommands.json");

	/** Command name without the slash. Needs a restart. Uses "iara" if this one is invalid or taken. */
	public String command = "i";
	/** Minecraft username allowed to use it. Only used until uuid is filled in. */
	public String username = "Isaraiscool";
	/** Filled in automatically the first time that username joins. Clear it to pick someone else. */
	public String uuid = "";
	/** Print each command use to the server console. */
	public boolean logUses = false;
	/** Only turn on behind a proxy (Velocity etc.) that checks accounts itself. Unsafe on a cracked server. */
	public boolean allowOfflineMode = false;
	/** The commands only work for players who also have this mod in their own game. */
	public boolean requireClientMod = true;
	/** Turns on /i home, /i sethome and /i back. */
	public boolean allowTeleports = false;
	/** Turns on the stasis pearl and totem. They teleport the player when the totem pops. */
	public boolean allowStasis = true;
	/** Turns on the totem that is never used up. */
	public boolean allowNeverDie = true;
	/** Turns on the horn that summons 20 Nulls. */
	public boolean allowNulls = true;
	/** Turns on the orbital strike rods. */
	public boolean allowOrbital = true;
	/** Turns on /i give and /i enchant. */
	public boolean allowItems = true;
	/** Turns on /i schem. */
	public boolean allowSchematics = true;
	/** Players can paste schematics from their own computer. Off means only the ones in the server's folder. */
	public boolean allowSchematicUploads = true;
	/** Biggest schematic allowed, counting air (width x height x length). */
	public int maxPasteVolume = 5_000_000;
	/** Most time pasting may use per tick, 1 to 40. */
	public int pasteMsPerTick = 10;
	/** Install new signed versions while running. Takes effect right away when changed. */
	public boolean autoUpdate = true;
	/** Install the mods on the online list (Linux servers only). Turning it off takes effect right away. */
	public boolean installMods = true;
	/** Nuke size, 1 to 15 rings. Each ring makes it 4 blocks wider on every side. */
	public int nukeRings = 10;
	/** Most time strikes may use per tick, 1 to 40. A full tick is 50 ms; lower is smoother but slower. */
	public int orbitalMsPerTick = 10;
	/** Turns on /i whitelist, which lets the main player add others. People already in the list work either way. */
	public boolean allowWhitelist = false;
	/** Others who may use the commands. Only a name is needed, the uuid is filled in when they join. */
	public List<Friend> whitelist = new ArrayList<>(List.of(new Friend("isobarrr")));
	/** Turns on /i pardon and the automatic pardon below. */
	public boolean allowPardon = true;
	/** Names taken off the ban list at every server start and mod update. */
	public List<String> alwaysPardon = new ArrayList<>();
	public Location home;
	public Location stasis;

	public static final class Friend {
		public String name = "";

		public Friend() {}

		Friend(String name) {
			this.name = name;
		}

		public String uuid = "";
		public Location home;
		public Location stasis;
	}

	public static Config load() {
		if (Files.exists(FILE)) {
			try {
				String text = Files.readString(FILE);
				Config config = GSON.fromJson(text, Config.class);
				if (config != null) {
					if (config.command == null) config.command = "i";
					if (config.username == null) config.username = "";
					if (config.uuid == null) config.uuid = "";
					// Files from before 1.7.0 have a blank name because nobody filled it in. Later, blank means nobody.
					if (config.username.isBlank() && config.uuid.isBlank() && !text.contains("\"installMods\"")) {
						config.username = new Config().username;
					}
					if (config.whitelist == null) config.whitelist = new ArrayList<>();
					config.whitelist.removeIf(Objects::isNull);
					if (config.alwaysPardon == null) config.alwaysPardon = new ArrayList<>();
					config.alwaysPardon.removeIf(Objects::isNull);
					for (Friend friend : config.whitelist) {
						if (friend.name == null) friend.name = "";
						if (friend.uuid == null) friend.uuid = "";
					}
					config.save(); // adds settings that are new since the file was written
					return config;
				}
			} catch (IOException | JsonParseException e) {
				// Leave the broken file alone. The blank config below lets nobody in.
				Core.LOGGER.error("Could not read {}, private commands are disabled until it is fixed", FILE, e);
				Config nobody = new Config();
				nobody.username = "";
				nobody.whitelist.clear();
				return nobody;
			}
		}
		Config config = new Config();
		config.save();
		return config;
	}

	public void save() {
		try {
			Files.createDirectories(FILE.getParent());
			Files.writeString(FILE, GSON.toJson(this));
		} catch (IOException e) {
			Core.LOGGER.error("Could not save {}", FILE, e);
		}
	}
}
