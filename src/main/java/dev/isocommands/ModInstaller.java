package dev.isocommands;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import java.util.zip.ZipFile;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

/** Downloads the mods on the online list from Modrinth or GitHub releases, then restarts so the Supervisor can install them. */
final class ModInstaller {
	private static final String LIST = System.getProperty("isocommands.modList",
			"https://raw.githubusercontent.com/Isaraiscool/isocommands/main/server/mods.txt");
	private static final int CHECK_SECONDS = Integer.getInteger("isocommands.modCheckSeconds", 300);
	private static final int WARN_SECONDS = 30;
	private static final int MAX_BYTES = 200 << 20;
	private static final Path CONFIG = FabricLoader.getInstance().getConfigDir();
	static final Path MODS = FabricLoader.getInstance().getGameDir().resolve("mods");
	static final Path DATA = CONFIG.resolve("isocommands").resolve("mods");
	private static final Path STAGED = DATA.resolve("new");

	private static final HttpClient HTTP = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();
	private static ScheduledExecutorService worker;
	private static String lastError = "";
	private static boolean restarting;

	/** github:owner/repo@tag */
	private static final Pattern GITHUB = Pattern.compile("github:([\\w.-]+/[\\w.-]+)@([\\w.+-]+)");

	/** Modrinth always gives a checksum. GitHub gives one for most files, so it can be null there. */
	private record Download(String source, String name, String url, String algorithm, String checksum) {}

	private ModInstaller() {}

	/** Read each time, so turning it off needs no restart. */
	static boolean enabled() {
		Path file = CONFIG.resolve("isocommands.json");
		if (!Files.exists(file)) return true;
		try {
			JsonObject config = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
			return !config.has("installMods") || config.get("installMods").getAsBoolean();
		} catch (IOException | RuntimeException e) {
			return false;
		}
	}

	static void start(MinecraftServer server) {
		if (System.getenv(Supervisor.CHILD) == null || !PreLaunch.supported()) return;
		worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("isocommands mods").factory());
		// Some mods crash right after the start, so wait a little before calling it good.
		worker.schedule(() -> {
			try {
				Files.writeString(DATA.resolve("started"), "");
			} catch (IOException e) {
				Core.LOGGER.error("Could not write to {}", DATA, e);
			}
		}, 10, TimeUnit.SECONDS);
		worker.scheduleWithFixedDelay(() -> check(server), 15, CHECK_SECONDS, TimeUnit.SECONDS);
	}

	static void stop() {
		if (worker != null) worker.shutdownNow();
		worker = null;
		if (!restarting) return;
		// Another mod may keep the program open after the world is saved, which would block the restart.
		Thread.ofPlatform().daemon().start(() -> {
			try {
				Thread.sleep(Duration.ofSeconds(60));
			} catch (InterruptedException ignored) {
				// nothing interrupts it
			}
			Runtime.getRuntime().halt(0);
		});
	}

	private static void check(MinecraftServer server) {
		if (restarting || !enabled()) return;
		try {
			String list = String.join("\n", readList());
			if (list.equals(text("list.txt")) || list.equals(text("failed.txt"))) return;
			Map<String, String> installed = Supervisor.read(DATA.resolve("files.txt"));
			Map<String, String> wanted = download(list.isEmpty() ? List.of() : List.of(list.split("\n")), installed);
			if (wanted.equals(installed)) {
				Files.writeString(DATA.resolve("list.txt"), list);
				return;
			}
			Files.writeString(STAGED.resolve("list.txt"), list);
			Files.write(STAGED.resolve("files.txt"), wanted.entrySet().stream().map(file -> file.getValue() + " " + file.getKey()).toList());
			restart(server, wanted);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception e) {
			if (!e.toString().equals(lastError)) Core.LOGGER.warn("Couldn't check the mod list: {}", e.toString());
			lastError = e.toString();
		}
	}

	private static void restart(MinecraftServer server, Map<String, String> wanted) throws Exception {
		restarting = true;
		for (int left = WARN_SECONDS; left > 0 && server.getPlayerCount() > 0; left--) {
			// Above the hotbar: not in chat and not in the log.
			Component message = Component.literal("Restarting in " + left + "s to update mods");
			server.execute(() -> server.getPlayerList().getPlayers().forEach(player -> player.sendOverlayMessage(message)));
			Thread.sleep(1000);
		}
		while (server.submit(() -> Core.part().busy()).get()) Thread.sleep(1000);
		Core.LOGGER.info("Restarting with these mods from the list: {}", wanted.isEmpty() ? "none" : String.join(", ", wanted.keySet()));
		Files.writeString(DATA.resolve("restart"), "");
		server.execute(() -> server.halt(false));
	}

	private static String text(String name) throws IOException {
		Path file = DATA.resolve(name);
		return Files.exists(file) ? Files.readString(file) : null;
	}

	private static TreeSet<String> readList() throws IOException, InterruptedException {
		TreeSet<String> names = new TreeSet<>();
		for (String line : new String(fetch(LIST, 100_000), StandardCharsets.UTF_8).lines().toList()) {
			String name = line.split("#", 2)[0].strip();
			if (name.isEmpty()) continue;
			if (!name.matches("[\\w!@$()`.+,\"'-]{2,64}") && !GITHUB.matcher(name).matches()) throw new IOException("not a mod name: " + name);
			names.add(name);
		}
		return names;
	}

	/** Puts the wanted jars in STAGED and returns file name to checksum. */
	private static Map<String, String> download(List<String> names, Map<String, String> installed) throws Exception {
		Supervisor.clear(STAGED);
		Map<String, String> wanted = new TreeMap<>();
		List<Download> files = new ArrayList<>(resolve(names.stream().filter(name -> !GITHUB.matcher(name).matches()).toList()));
		for (String name : names) {
			Matcher github = GITHUB.matcher(name);
			if (github.matches()) fromGitHub(name, github.group(1), github.group(2)).ifPresent(files::add);
		}
		for (Download file : files) {
			String name = file.name;
			if (!name.matches("[^./\\\\\\p{Cntrl}][^/\\\\\\p{Cntrl}]*\\.jar")) throw new IOException("bad file name " + name);
			if (!file.url.startsWith("https://cdn.modrinth.com/") && !file.url.startsWith("https://github.com/")) {
				throw new IOException("unexpected download address for " + name);
			}
			boolean ours = installed.containsKey(name);
			if (wanted.containsKey(name) || !ours && Files.exists(MODS.resolve(name))) {
				Core.LOGGER.info("Skipping {}: there already is a {}", file.source, name);
				continue; // the owner's own copy wins
			}
			boolean same = ours && file.algorithm.equals("SHA-512") && installed.get(name).equals(file.checksum) && Files.exists(MODS.resolve(name));
			byte[] jar = same ? Files.readAllBytes(MODS.resolve(name)) : fetch(file.url, MAX_BYTES);
			if (file.checksum != null && !hash(file.algorithm, jar).equals(file.checksum)) {
				throw new IOException(name + " doesn't match its checksum");
			}
			Path target = STAGED.resolve(name);
			Files.write(target, jar);
			String problem = problem(target, installed);
			if (problem == null) {
				wanted.put(name, hash("SHA-512", jar));
			} else {
				Core.LOGGER.info("Skipping {}: {}", file.source, problem);
				Files.delete(target);
			}
		}
		return wanted;
	}

	private static String hash(String algorithm, byte[] data) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(data));
	}

	/** Why this jar shouldn't be installed, or null if it's fine. */
	private static String problem(Path jar, Map<String, String> installed) {
		JsonObject mod;
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			var entry = zip.getEntry("fabric.mod.json");
			if (entry == null) return "it is not a Fabric mod";
			mod = JsonParser.parseString(new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
			if (is(mod, "environment", "client")) return "it only runs on players' computers";
			ModContainer loaded = FabricLoader.getInstance().getModContainer(mod.get("id").getAsString()).orElse(null);
			if (loaded == null || loaded.getOrigin().getKind() != ModOrigin.Kind.PATH) return null;
			boolean fromList = loaded.getOrigin().getPaths().stream().anyMatch(path -> installed.containsKey(path.getFileName().toString()));
			return fromList ? null : "the server already has it";
		} catch (IOException | RuntimeException e) {
			return "its jar is broken";
		}
	}

	/** The jar of exactly that release. Newer releases are ignored until the list names them. */
	private static Optional<Download> fromGitHub(String source, String repository, String tag) throws Exception {
		JsonObject release;
		try {
			release = JsonParser.parseString(new String(fetch("https://api.github.com/repos/" + repository + "/releases/tags/" + encode(tag),
					10 << 20), StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (FileNotFoundException e) {
			Core.LOGGER.warn("Skipping {}: there is no such public release on GitHub", source);
			return Optional.empty();
		}
		List<JsonObject> jars = release.getAsJsonArray("assets").asList().stream().map(JsonElement::getAsJsonObject)
				.filter(asset -> asset.get("name").getAsString().matches("(?i)(?!.*-(sources|dev|javadoc|api)\\.jar$).*\\.jar")).toList();
		if (jars.size() > 1) {
			// Releases often hold one jar per loader.
			List<JsonObject> fabric = jars.stream().filter(asset -> asset.get("name").getAsString().toLowerCase(Locale.ROOT).contains("fabric")).toList();
			if (!fabric.isEmpty()) jars = fabric;
		}
		if (jars.size() != 1) {
			Core.LOGGER.warn("Skipping {}: the release must have exactly one mod jar, but it has {}", source, jars.size());
			return Optional.empty();
		}
		JsonObject jar = jars.getFirst();
		String digest = jar.has("digest") && !jar.get("digest").isJsonNull() ? jar.get("digest").getAsString() : "";
		return Optional.of(new Download(source, jar.get("name").getAsString(), jar.get("browser_download_url").getAsString(),
				"SHA-256", digest.startsWith("sha256:") ? digest.substring(7) : null));
	}

	/** The newest file of each mod and of everything those require. */
	private static List<Download> resolve(List<String> names) throws Exception {
		String game = SharedConstants.getCurrentVersion().name();
		Map<String, Download> found = new HashMap<>();
		ArrayDeque<String[]> queue = new ArrayDeque<>();
		for (String name : names) queue.add(new String[] {name, name});
		while (!queue.isEmpty()) {
			String[] next = queue.remove();
			String name = next[0];
			String reason = next[1];
			JsonObject project;
			try {
				project = modrinth("project/" + encode(name)).getAsJsonObject();
			} catch (FileNotFoundException e) {
				Core.LOGGER.warn("Skipping {}: there is no mod called {} on Modrinth", reason, name);
				continue;
			}
			String id = project.get("id").getAsString();
			String slug = project.get("slug").getAsString();
			if (found.containsKey(id)) continue;
			if (is(project, "server_side", "unsupported")) {
				Core.LOGGER.warn("Skipping {}: {} doesn't run on servers", reason, slug);
				continue;
			}
			if (is(project, "client_side", "required")) {
				Core.LOGGER.warn("Skipping {}: every player would have to install {} to join", reason, slug);
				continue;
			}
			JsonArray versions = modrinth("project/" + id + "/version?loaders=" + encode("[\"fabric\"]")
					+ "&game_versions=" + encode("[\"" + game + "\"]")).getAsJsonArray();
			JsonObject version = StreamSupport.stream(versions.spliterator(), false).map(JsonElement::getAsJsonObject)
					.max(Comparator.comparing((JsonObject v) -> is(v, "version_type", "release"))
							.thenComparing(v -> v.get("date_published").getAsString())).orElse(null);
			if (version == null) {
				Core.LOGGER.warn("Skipping {}: {} has no Fabric {} version", reason, slug, game);
				continue;
			}
			List<JsonObject> files = version.getAsJsonArray("files").asList().stream().map(JsonElement::getAsJsonObject).collect(Collectors.toList());
			JsonObject file = files.stream().filter(f -> f.get("primary").getAsBoolean()).findFirst().orElse(files.getFirst());
			found.put(id, new Download(slug, file.get("filename").getAsString(), file.get("url").getAsString(),
					"SHA-512", file.getAsJsonObject("hashes").get("sha512").getAsString()));
			for (JsonElement element : version.getAsJsonArray("dependencies")) {
				JsonObject needed = element.getAsJsonObject();
				if (is(needed, "dependency_type", "required") && needed.has("project_id") && !needed.get("project_id").isJsonNull()) {
					queue.add(new String[] {needed.get("project_id").getAsString(), reason});
				}
			}
		}
		return List.copyOf(found.values());
	}

	private static boolean is(JsonObject object, String key, String value) {
		return object.has(key) && !object.get(key).isJsonNull() && object.get(key).getAsString().equals(value);
	}

	private static String encode(String text) {
		return URLEncoder.encode(text, StandardCharsets.UTF_8);
	}

	private static JsonElement modrinth(String path) throws IOException, InterruptedException {
		return JsonParser.parseString(new String(fetch("https://api.modrinth.com/v2/" + path, 10 << 20), StandardCharsets.UTF_8));
	}

	private static byte[] fetch(String address, int limit) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(120))
				.header("User-Agent", "fabric-server-mod-updater").build();
		HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream body = response.body()) {
			if (response.statusCode() == 404) throw new FileNotFoundException(address);
			if (response.statusCode() != 200) throw new IOException(address + " answered " + response.statusCode());
			byte[] bytes = body.readNBytes(limit + 1);
			if (bytes.length > limit) throw new IOException(address + " is too big");
			return bytes;
		}
	}
}
