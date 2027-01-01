package dev.isocommands.live;

import dev.isocommands.Core;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/** Stored in config/isocommands.json. */
public final class Config {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("isocommands.json");

	/** Command name without the slash. Needs a restart. Uses "iara" if this one is invalid or taken. */
	public String command = "i";
	/** Minecraft username allowed to use it. Only used until uuid is filled in. */
	public String username = "";
	/** Filled in automatically the first time that username joins. Clear it to pick someone else. */
	public String uuid = "";
	/** Print each command use to the server console. */
	public boolean logUses = false;
	/** Only turn on behind a proxy (Velocity etc.) that checks accounts itself. Unsafe on a cracked server. */
	public boolean allowOfflineMode = false;
	/** Turns on /i home, /i sethome and /i back. */
	public boolean allowTeleports = false;
	/** Turns on the stasis pearl and totem. They teleport the player when the totem pops. */
	public boolean allowStasis = true;
	/** Turns on the orbital strike rods. */
	public boolean allowOrbital = true;
	/** Turns on /i give and /i enchant. */
	public boolean allowItems = true;
	/** Turns on /i schem. */
	public boolean allowSchematics = true;
	/** Biggest schematic allowed, counting air (width x height x length). */
	public int maxPasteVolume = 5_000_000;
	/** Most time pasting may use per tick, 1 to 40. */
	public int pasteMsPerTick = 10;
	/** Install new signed versions while running. Takes effect right away when changed. */
	public boolean autoUpdate = true;
	/** Nuke size in blocks, 5 to 60. */
	public int nukeRadius = 30;
	/** Most time strikes may use per tick, 1 to 40. A full tick is 50 ms; lower is smoother but slower. */
	public int orbitalMsPerTick = 10;
	public Location home;
	public Location stasis;

	public static Config load() {
		if (Files.exists(FILE)) {
			try {
				Config config = GSON.fromJson(Files.readString(FILE), Config.class);
				if (config != null) {
					if (config.command == null) config.command = "i";
					if (config.username == null) config.username = "";
					if (config.uuid == null) config.uuid = "";
					config.save(); // adds settings that are new since the file was written
					return config;
				}
			} catch (IOException | JsonParseException e) {
				// Leave the broken file alone. The blank config below lets nobody in.
				Core.LOGGER.error("Could not read {}, private commands are disabled until it is fixed", FILE, e);
				return new Config();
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
