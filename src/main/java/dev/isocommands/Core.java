package dev.isocommands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The fixed part: hooks into the game once and passes everything on to the current LivePart. */
public final class Core implements ModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("isocommands");
	/** An update only installs itself if it was built for the same number. */
	static final int API = 5;
	private static final String LIVE_PACKAGE = "dev.isocommands.live.";
	private static final String LIVE_CLASS = LIVE_PACKAGE + "Live";
	static final String BUILT_IN = FabricLoader.getInstance().getModContainer("isocommands").orElseThrow()
			.getMetadata().getVersion().getFriendlyString();

	private record Waiting(String version, byte[] jar, Runnable installed) {}

	private static volatile Waiting waiting;
	private static volatile String version = BUILT_IN;
	private static LivePart part;
	private static String command;
	private static CommandBuildContext registries;

	public static LivePart part() {
		return part;
	}

	public static String version() {
		return version;
	}

	@Override
	public void onInitialize() {
		ClientCheck.register();
		ClientFiles.register();
		part = builtIn();
		Updater.loadSaved();
		part.start();

		CommandRegistrationCallback.EVENT.register((dispatcher, context, environment) -> {
			registries = context;
			command = part.register(dispatcher, context);
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> part.joined(handler.getPlayer(), server));
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> part.respawned(newPlayer));
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ServerPlayer player) part.died(player);
		});
		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> part.allowDamage(entity, source.getEntity()));
		ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> part.allowDeath(entity));
		ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> part.entityLoaded(entity));
		UseItemCallback.EVENT.register((player, level, hand) ->
				player instanceof ServerPlayer serverPlayer && part.useItem(serverPlayer, player.getItemInHand(hand))
						? InteractionResult.SUCCESS : InteractionResult.PASS);
		ServerTickEvents.END_SERVER_TICK.register(Core::tick);
		ServerLifecycleEvents.SERVER_STARTED.register(Updater::start);
		ServerLifecycleEvents.SERVER_STARTED.register(ModInstaller::start);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			Updater.stop();
			ModInstaller.stop();
			waiting = null;
			part.stop();
		});
	}

	private static void tick(MinecraftServer server) {
		try {
			part.tick(server);
		} catch (RuntimeException | LinkageError e) {
			if (version.equals(BUILT_IN)) throw e;
			// A bad update must not take the server down, now or after every restart.
			LOGGER.error("Update {} failed, going back to {}", version, BUILT_IN, e);
			Updater.forget(version);
			swap(server, builtIn(), BUILT_IN);
			return;
		}
		Waiting next = waiting;
		if (next == null || part.busy()) return;
		waiting = null;
		String before = version;
		try {
			swap(server, load(next.jar), next.version);
		} catch (Exception | LinkageError e) {
			LOGGER.error("Update {} could not be used, staying on {}", next.version, before, e);
			Updater.forget(next.version);
			return;
		}
		next.installed.run();
		LOGGER.info("Updated from {} to {} without a restart", before, version);
	}

	/** Used by the updater once a download has been checked. Swapped in at the end of a tick. */
	static void swapSoon(String version, byte[] jar, Runnable installed) {
		waiting = new Waiting(version, jar, installed);
	}

	/** Used at startup, before anything is running. */
	static void useSaved(String savedVersion, byte[] jar) throws Exception {
		part = load(jar);
		version = savedVersion;
	}

	private static void swap(MinecraftServer server, LivePart next, String nextVersion) {
		CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
		LivePart old = part;
		String oldCommand = command;
		try {
			old.stop();
		} catch (RuntimeException | LinkageError e) {
			LOGGER.warn("Version {} did not stop cleanly", version, e); // it may be the broken one we are leaving
		}
		remove(dispatcher, oldCommand);
		try {
			next.start();
			command = next.register(dispatcher, registries);
		} catch (RuntimeException | LinkageError e) {
			// Whatever it managed to register under the old name goes, then the old one comes back.
			remove(dispatcher, oldCommand);
			old.start();
			command = old.register(dispatcher, registries);
			throw e;
		}
		part = next;
		version = nextVersion;
		server.getPlayerList().getPlayers().forEach(player -> server.getCommands().sendCommands(player));
	}

	/** The command library can only add, so take the command out of its three maps directly. */
	private static void remove(CommandDispatcher<CommandSourceStack> dispatcher, String name) {
		try {
			for (String map : new String[] {"children", "literals", "arguments"}) {
				Field field = CommandNode.class.getDeclaredField(map);
				field.setAccessible(true);
				((Map<?, ?>) field.get(dispatcher.getRoot())).remove(name);
			}
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	private static LivePart builtIn() {
		try {
			return (LivePart) Class.forName(LIVE_CLASS).getConstructor().newInstance();
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	private static LivePart load(byte[] jar) throws Exception {
		return (LivePart) new LiveLoader(jar).loadClass(LIVE_CLASS).getConstructor().newInstance();
	}

	/** Takes only the live package from the update, and everything else from the running game. */
	private static final class LiveLoader extends ClassLoader {
		private final Map<String, byte[]> classes = new HashMap<>();

		LiveLoader(byte[] jar) throws IOException {
			super(Core.class.getClassLoader());
			try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
				for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
					String name = entry.getName().replace('/', '.');
					if (name.startsWith(LIVE_PACKAGE) && name.endsWith(".class")) {
						classes.put(name.substring(0, name.length() - 6), zip.readAllBytes());
					}
				}
			}
		}

		@Override
		protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
			if (!name.startsWith(LIVE_PACKAGE)) return super.loadClass(name, resolve);
			synchronized (getClassLoadingLock(name)) {
				Class<?> loaded = findLoadedClass(name);
				if (loaded != null) return loaded;
				byte[] bytes = classes.get(name);
				if (bytes == null) throw new ClassNotFoundException(name);
				return defineClass(name, bytes, 0, bytes.length);
			}
		}
	}
}
