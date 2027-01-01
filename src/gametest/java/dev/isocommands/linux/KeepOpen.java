package dev.isocommands.linux;

import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.gametest.framework.GameTestHelper;

/** Used by tools/test_linux.py: a server that stays open, and that crashes on start if a chosen mod is present. */
public class KeepOpen implements ModInitializer {
	@Override
	public void onInitialize() {
		try {
			String bad = Files.exists(Path.of("crash-with")) ? Files.readString(Path.of("crash-with")).strip() : "";
			if (!bad.isEmpty() && FabricLoader.getInstance().isModLoaded(bad)) throw new IllegalStateException("crashing because of " + bad);
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
		// Test mode runs ticks as fast as it can, so slow it down to normal.
		ServerTickEvents.END_SERVER_TICK.register(server -> java.util.concurrent.locks.LockSupport.parkNanos(50_000_000));
		System.out.println("LOADED " + FabricLoader.getInstance().getAllMods().stream().map(mod -> mod.getMetadata().getId()).sorted().toList());
	}

	@GameTest(maxTicks = 1_000_000)
	public void stayOpen(GameTestHelper helper) {
		System.out.println("SERVER OPEN");
	}
}
