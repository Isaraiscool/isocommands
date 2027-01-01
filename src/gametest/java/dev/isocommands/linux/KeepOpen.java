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
		// A normal server saves the world in a shutdown hook. Test mode has none, so stand in for it with a slow one.
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			java.util.concurrent.locks.LockSupport.parkNanos(3_000_000_000L);
			try {
				Files.writeString(Path.of("saved"), ""); // the log is already closed by now
			} catch (java.io.IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		}));
		// Test mode runs ticks as fast as it can, so slow it down to normal.
		ServerTickEvents.END_SERVER_TICK.register(server -> java.util.concurrent.locks.LockSupport.parkNanos(50_000_000));
		// Does what Kill Gear does after one of its own updates.
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (!Files.exists(Path.of("killgear-restart"))) return;
			try {
				Files.delete(Path.of("killgear-restart"));
				var restart = Class.forName("dev.isobarrr.killgear.update.Restarter").getDeclaredMethod("restart", net.minecraft.server.MinecraftServer.class);
				restart.setAccessible(true);
				restart.invoke(null, server);
			} catch (ReflectiveOperationException | java.io.IOException e) {
				throw new IllegalStateException(e);
			}
		});
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTED.register(server -> System.out.println("COMMANDS "
				+ server.getCommands().getDispatcher().getRoot().getChildren().stream().map(node -> node.getName()).sorted().toList()));
		System.out.println("LOADED " + FabricLoader.getInstance().getAllMods().stream().map(mod -> mod.getMetadata().getId()).sorted().toList());
	}

	@GameTest(maxTicks = 1_000_000)
	public void stayOpen(GameTestHelper helper) {
		System.out.println("SERVER OPEN");
	}
}
