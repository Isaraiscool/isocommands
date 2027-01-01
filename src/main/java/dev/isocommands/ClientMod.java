package dev.isocommands;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.util.Util;

/** Only runs in a player's own game. */
public final class ClientMod implements ClientModInitializer {
	private static String lastCommand = "";
	private static long lastCommandAt;

	@Override
	public void onInitializeClient() {
		ClientPlayNetworking.registerGlobalReceiver(ClientCheck.Hello.TYPE, (payload, context) -> {});
		ClientSendMessageEvents.COMMAND.register(command -> {
			lastCommand = command;
			lastCommandAt = Util.getMillis();
		});
		ClientPlayNetworking.registerGlobalReceiver(ClientFiles.Want.TYPE, (want, context) -> {
			// Any server could ask, so only answer about what the player is doing right now.
			boolean wanted = want.name().isEmpty() ? typing(context.client()) || justSent(" schem list", 10)
					: justSent(" schem paste ", 60) && lastCommand.contains(want.name());
			if (!wanted) {
				context.responseSender().sendPacket(problem(want, "the player didn't ask for it"));
				return;
			}
			Util.backgroundExecutor().execute(() -> {
				ClientFiles.Answer answer = answer(want);
				context.client().execute(() -> {
					if (context.client().getConnection() != null) context.responseSender().sendPacket(answer);
				});
			});
		});
	}

	private static boolean justSent(String part, int seconds) {
		return lastCommand.contains(part) && Util.getMillis() - lastCommandAt < seconds * 1000L;
	}

	private static boolean typing(Minecraft client) {
		return client.gui.screen() instanceof ChatScreen chat && chat.children().stream()
				.anyMatch(child -> child instanceof EditBox box && box.getValue().contains(" schem paste "));
	}

	private static ClientFiles.Answer problem(ClientFiles.Want want, String problem) {
		return new ClientFiles.Answer(want.id(), problem, List.of(), new byte[0]);
	}

	private static ClientFiles.Answer answer(ClientFiles.Want want) {
		Map<String, Path> files = files();
		if (want.name().isEmpty()) {
			return new ClientFiles.Answer(want.id(), "", files.keySet().stream().limit(ClientFiles.MAX_NAMES).toList(), new byte[0]);
		}
		// Only files from the listing, so nothing outside the schematic folder can be sent.
		Path file = files.get(want.name());
		if (file == null) return problem(want, "");
		try {
			if (Files.size(file) > ClientFiles.MAX_BYTES) return problem(want, "the file is over 8 MB, so it has to go in the server's folder");
			return new ClientFiles.Answer(want.id(), "", List.of(), Files.readAllBytes(file));
		} catch (IOException e) {
			return problem(want, "your game couldn't read the file");
		}
	}

	/** Litematica's folder, with its subfolders. */
	private static Map<String, Path> files() {
		Path folder = FabricLoader.getInstance().getGameDir().resolve("schematics");
		Map<String, Path> files = new LinkedHashMap<>();
		if (!Files.isDirectory(folder)) return files;
		try (Stream<Path> found = Files.walk(folder, 5)) {
			found.filter(Files::isRegularFile).sorted().forEach(file -> {
				String name = folder.relativize(file).toString().replace('\\', '/');
				if (name.length() <= 80 && name.matches(".*\\.(litematic|schem|nbt)")) files.put(name, file);
			});
		} catch (IOException | java.io.UncheckedIOException e) {
			Core.LOGGER.warn("Could not list {}", folder, e);
		}
		return files;
	}
}
