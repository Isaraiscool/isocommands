package dev.isocommands;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * A tiny separate program that runs the real server as its child, so mods can be changed while the server is down.
 * It runs without Minecraft or any library: only plain Java here.
 */
public final class Supervisor {
	/** Set for the real server, so it knows it has a supervisor. */
	static final String CHILD = "ISOCOMMANDS_SUPERVISED";
	private static final long START_MINUTES = 10;

	private final Path mods;
	private final Path data;
	private volatile Process server;
	private volatile boolean stopping;

	private Supervisor(Path mods, Path data) {
		this.mods = mods;
		this.data = data;
	}

	/** Arguments: mods folder, data folder, then the command that starts the server. */
	public static void main(String[] args) throws Exception {
		Supervisor supervisor = new Supervisor(Path.of(args[0]), Path.of(args[1]));
		System.exit(supervisor.run(List.of(args).subList(2, args.length)));
	}

	private static void log(String text) {
		System.out.println("[isocommands] " + text);
	}

	private int run(List<String> command) throws Exception {
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			stopping = true;
			Process running = server;
			if (running == null) return;
			running.destroy(); // asks it to save and stop
			try {
				running.waitFor();
			} catch (InterruptedException ignored) {
				// shutting down anyway
			}
		}));
		if (Files.exists(data.resolve("undo.txt"))) {
			log("The last mod change didn't finish, undoing it");
			rollBack();
		}
		boolean trying = false;
		while (true) {
			Files.deleteIfExists(data.resolve("restart"));
			Files.deleteIfExists(data.resolve("started"));
			ProcessBuilder builder = new ProcessBuilder(command).inheritIO();
			builder.environment().put(CHILD, "1");
			server = builder.start();
			if (trying) {
				trying = false;
				if (!started()) {
					if (stopping) return server.waitFor();
					log("The server didn't start with the new mods, putting the old ones back");
					stop();
					rollBack();
					continue;
				}
				Files.deleteIfExists(data.resolve("undo.txt"));
				Files.deleteIfExists(data.resolve("failed.txt"));
			}
			int code = server.waitFor();
			if (stopping || !Files.exists(data.resolve("restart"))) return code;
			try {
				install();
				trying = true;
			} catch (IOException e) {
				log("Couldn't install the mods: " + e);
				rollBack();
			}
		}
	}

	private boolean started() throws InterruptedException {
		long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(START_MINUTES);
		while (System.nanoTime() < end && !stopping) {
			if (Files.exists(data.resolve("started"))) return true;
			if (server.waitFor(500, TimeUnit.MILLISECONDS)) return false;
		}
		return false;
	}

	private void stop() throws InterruptedException {
		server.destroy();
		if (!server.waitFor(2, TimeUnit.MINUTES)) server.destroyForcibly().waitFor();
	}

	private void install() throws IOException {
		Path staged = data.resolve("new");
		Path old = data.resolve("old");
		Map<String, String> before = read(data.resolve("files.txt"));
		Map<String, String> after = read(staged.resolve("files.txt"));
		clear(old);
		for (String name : before.keySet()) {
			if (Files.exists(mods.resolve(name))) Files.copy(mods.resolve(name), old.resolve(name));
		}
		for (String file : new String[] {"files.txt", "list.txt"}) {
			if (Files.exists(data.resolve(file))) Files.copy(data.resolve(file), old.resolve(file));
		}
		// Written before anything changes, so a power cut halfway can be undone.
		Files.copy(staged.resolve("files.txt"), data.resolve("undo.txt"), StandardCopyOption.REPLACE_EXISTING);
		for (String name : after.keySet()) put(staged.resolve(name), mods.resolve(name));
		for (String name : before.keySet()) {
			if (!after.containsKey(name)) Files.deleteIfExists(mods.resolve(name));
		}
		put(staged.resolve("files.txt"), data.resolve("files.txt"));
		put(staged.resolve("list.txt"), data.resolve("list.txt"));
	}

	private void rollBack() throws IOException {
		Path undo = data.resolve("undo.txt");
		if (!Files.exists(undo)) return;
		Path old = data.resolve("old");
		Map<String, String> before = read(old.resolve("files.txt"));
		for (String name : read(undo).keySet()) {
			if (!before.containsKey(name)) Files.deleteIfExists(mods.resolve(name));
		}
		for (String name : before.keySet()) {
			if (Files.exists(old.resolve(name))) put(old.resolve(name), mods.resolve(name));
		}
		// Remembered, so the same list isn't tried over and over.
		if (Files.exists(data.resolve("new/list.txt"))) put(data.resolve("new/list.txt"), data.resolve("failed.txt"));
		for (String file : new String[] {"files.txt", "list.txt"}) {
			if (Files.exists(old.resolve(file))) put(old.resolve(file), data.resolve(file));
			else Files.deleteIfExists(data.resolve(file));
		}
		Files.delete(undo);
	}

	/** Never leaves a half-written file under the final name. */
	private static void put(Path from, Path to) throws IOException {
		Path temporary = to.resolveSibling(to.getFileName() + ".tmp");
		Files.copy(from, temporary, StandardCopyOption.REPLACE_EXISTING);
		Files.move(temporary, to, StandardCopyOption.REPLACE_EXISTING);
	}

	static void clear(Path folder) throws IOException {
		Files.createDirectories(folder);
		List<Path> files = new ArrayList<>();
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
			stream.forEach(files::add);
		}
		for (Path file : files) Files.delete(file);
	}

	/** Lines of "checksum file name", as a map from file name to checksum. */
	static Map<String, String> read(Path file) throws IOException {
		Map<String, String> files = new TreeMap<>();
		if (Files.exists(file)) {
			for (String line : Files.readAllLines(file)) {
				String[] parts = line.split(" ", 2);
				if (parts.length == 2) files.put(parts[1], parts[0]);
			}
		}
		return files;
	}
}
