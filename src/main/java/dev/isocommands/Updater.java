package dev.isocommands;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.Version;
import net.minecraft.SharedConstants;
import net.minecraft.server.MinecraftServer;

/** Looks for new versions and installs them unless "autoUpdate" is off in config/isocommands.json. */
public final class Updater {
	static String base = "https://github.com/Isaraiscool/isocommands/releases/latest/download/";
	/** Updates must be signed with the matching private key, which is not on GitHub. */
	static String publicKey = "MCowBQYDK2VwAyEARNAKzL0FbY5g0JhxxVh622/ALCpjl1LmS1ajZAy+RhM=";
	private static final int MAX_BYTES = 8 << 20;
	private static final int MINUTES = 10;
	private static final Path CONFIG = FabricLoader.getInstance().getConfigDir();
	static final Path SAVED = CONFIG.resolve("isocommands").resolve("update");

	private static final HttpClient HTTP = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();
	private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();
	private static ScheduledExecutorService worker;
	private static String announced = "";
	private static String lastError = "";

	record Manifest(String version, int api, String minecraft, String sha256) {}

	static void start(MinecraftServer server) {
		worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("isocommands updater").factory());
		worker.scheduleWithFixedDelay(() -> check(reply -> {}), 0, MINUTES, TimeUnit.MINUTES);
	}

	static void stop() {
		if (worker != null) worker.shutdownNow();
		worker = null;
	}

	/** Checks right away. The reply comes later, on the server thread. */
	public static void checkNow(MinecraftServer server, Consumer<String> reply) {
		if (worker != null) worker.execute(() -> check(text -> server.execute(() -> reply.accept(text))));
	}

	/** On unless the config says otherwise. Read each time, so turning it off needs no restart. */
	static boolean enabled() {
		try {
			JsonObject config = JsonParser.parseString(Files.readString(CONFIG.resolve("isocommands.json"))).getAsJsonObject();
			if (config.has("autoUpdate")) return config.get("autoUpdate").getAsBoolean();
		} catch (IOException | RuntimeException e) {
			return false;
		}
		return true;
	}

	static void check(Consumer<String> reply) {
		try {
			byte[] manifestBytes = download("update.json");
			byte[] signature = download("update.sig");
			Manifest manifest = verify(manifestBytes, signature);
			if (!isNewer(manifest.version, Core.version())) {
				reply.accept("You're on the newest version, " + Core.version());
				return;
			}
			if (FAILED.contains(manifest.version)) {
				reply.accept("Version " + manifest.version + " didn't work here, staying on " + Core.version());
				return;
			}
			if (manifest.api != Core.API || !manifest.minecraft.equals(SharedConstants.getCurrentVersion().name())) {
				announce(manifest, "needs the new jar installed by hand");
				reply.accept("Version " + manifest.version + " needs the new jar installed by hand");
				return;
			}
			if (!enabled()) {
				announce(manifest, "is available. Set autoUpdate to true in isocommands.json to install updates");
				reply.accept("Version " + manifest.version + " is out, but autoUpdate is off");
				return;
			}
			byte[] jar = download("isocommands.jar");
			checkHash(manifest, jar);
			Core.swapSoon(manifest.version, jar, () -> save(manifestBytes, signature, jar));
			reply.accept("Installing version " + manifest.version);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception e) {
			if (!e.toString().equals(lastError)) Core.LOGGER.warn("Update check failed: {}", e.toString());
			lastError = e.toString();
			reply.accept("Update check failed");
		}
	}

	private static void announce(Manifest manifest, String text) {
		if (announced.equals(manifest.version)) return;
		announced = manifest.version;
		Core.LOGGER.info("Version {} {}", manifest.version, text);
	}

	/** Brings back the last installed update after a restart. It is checked again, in case the files changed. */
	static void loadSaved() {
		if (!Files.exists(SAVED.resolve("update.json"))) return;
		try {
			Manifest manifest = verify(Files.readAllBytes(SAVED.resolve("update.json")), Files.readAllBytes(SAVED.resolve("update.sig")));
			byte[] jar = Files.readAllBytes(SAVED.resolve("isocommands.jar"));
			checkHash(manifest, jar);
			if (manifest.api != Core.API || !manifest.minecraft.equals(SharedConstants.getCurrentVersion().name())
					|| !isNewer(manifest.version, Core.BUILT_IN)) return;
			Core.useSaved(manifest.version, jar);
			Core.LOGGER.info("Using installed update {}", manifest.version);
		} catch (Exception | LinkageError e) {
			Core.LOGGER.error("Ignoring the saved update", e);
		}
	}

	private static void save(byte[] manifest, byte[] signature, byte[] jar) {
		try {
			Files.createDirectories(SAVED);
			Files.write(SAVED.resolve("isocommands.jar"), jar);
			Files.write(SAVED.resolve("update.sig"), signature);
			Files.write(SAVED.resolve("update.json"), manifest);
		} catch (IOException e) {
			Core.LOGGER.error("Could not save the update, it will be downloaded again after a restart", e);
		}
	}

	static void forget(String version) {
		FAILED.add(version);
		try {
			Files.deleteIfExists(SAVED.resolve("update.json"));
		} catch (IOException e) {
			Core.LOGGER.error("Could not delete {}", SAVED, e);
		}
	}

	static Manifest verify(byte[] manifest, byte[] signature) throws GeneralSecurityException {
		PublicKey key = KeyFactory.getInstance("Ed25519")
				.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)));
		Signature check = Signature.getInstance("Ed25519");
		check.initVerify(key);
		check.update(manifest);
		if (!check.verify(signature)) throw new GeneralSecurityException("wrong signature");
		return new Gson().fromJson(new String(manifest, StandardCharsets.UTF_8), Manifest.class);
	}

	private static void checkHash(Manifest manifest, byte[] jar) throws GeneralSecurityException {
		String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
		if (!hash.equals(manifest.sha256)) throw new GeneralSecurityException("the jar doesn't match the signature");
	}

	private static boolean isNewer(String version, String than) throws Exception {
		return Version.parse(version).compareTo(Version.parse(than)) > 0;
	}

	private static byte[] download(String name) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(base + name)).timeout(Duration.ofSeconds(60)).build();
		HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream body = response.body()) {
			if (response.statusCode() != 200) throw new IOException(name + " answered " + response.statusCode());
			byte[] bytes = body.readNBytes(MAX_BYTES + 1);
			if (bytes.length > MAX_BYTES) throw new IOException(name + " is too big");
			return bytes;
		}
	}
}
