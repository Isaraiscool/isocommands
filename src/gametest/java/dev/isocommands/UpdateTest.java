package dev.isocommands;

import com.mojang.authlib.GameProfile;
import com.sun.net.httpserver.HttpServer;
import dev.isocommands.test.OrbitalTest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;

/** Serves good, fake and broken updates from this computer and swaps them into the running server. */
public class UpdateTest {
	private static final Map<String, byte[]> FILES = new ConcurrentHashMap<>();
	private static final Path CONFIG = FabricLoader.getInstance().getConfigDir().resolve("isocommands.json");
	private final UUID owner = UUID.randomUUID();
	private volatile String reply;
	private KeyPair key;

	private static void check(boolean ok, String what) {
		if (!ok) throw new IllegalStateException("FAILED: " + what);
		System.out.println("UPDATE OK: " + what);
	}

	/** The current live classes as an update, optionally with one class missing. */
	private static byte[] jar(String without) throws Exception {
		Path folder = Path.of(Core.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(out); Stream<Path> files = Files.list(folder.resolve("dev/isocommands/live"))) {
			for (Path file : files.toList()) {
				if (file.getFileName().toString().equals(without)) continue;
				zip.putNextEntry(new ZipEntry("dev/isocommands/live/" + file.getFileName()));
				zip.write(Files.readAllBytes(file));
			}
		}
		return out.toByteArray();
	}

	private void publish(String version, int api, byte[] jar, KeyPair signer) throws Exception {
		String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
		byte[] manifest = ("{\"version\":\"" + version + "\",\"api\":" + api + ",\"minecraft\":\"26.3\",\"sha256\":\"" + sha + "\"}").getBytes();
		Signature signature = Signature.getInstance("Ed25519");
		signature.initSign(signer.getPrivate());
		signature.update(manifest);
		FILES.put("/update.json", manifest);
		FILES.put("/update.sig", signature.sign());
		FILES.put("/isocommands.jar", jar);
	}

	private void config(boolean autoUpdate) throws IOException {
		Files.writeString(CONFIG, "{\"uuid\":\"" + owner + "\",\"allowOfflineMode\":true,\"requireClientMod\":false,\"autoUpdate\":" + autoUpdate + "}");
	}

	private interface Step {
		void run() throws Exception;
	}

	private static Runnable quietly(Step step) {
		return () -> {
			try {
				step.run();
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		};
	}

	/** Publishes something, asks for a check, and looks at the result a little later. */
	private GameTestSequence attempt(GameTestHelper helper, GameTestSequence sequence, Step publish, Step result) {
		return sequence.thenExecute(quietly(() -> {
			publish.run();
			reply = null;
			Updater.checkNow(helper.getLevel().getServer(), text -> reply = text);
		})).thenWaitUntil(() -> helper.assertTrue(reply != null, "no reply yet")).thenIdle(5).thenExecute(quietly(result));
	}

	private boolean healWorks(GameTestHelper helper) throws Exception {
		FakePlayer player = FakePlayer.get(helper.getLevel(), new GameProfile(owner, "UpdateOwner"));
		player.setHealth(2);
		helper.getLevel().getServer().getCommands().getDispatcher().execute("i heal", player.createCommandSourceStack());
		return player.getHealth() == player.getMaxHealth();
	}

	private static boolean builtIn() {
		return Core.part().getClass().getClassLoader() == Core.class.getClassLoader();
	}

	@GameTest(maxTicks = 9000)
	public void updates(GameTestHelper helper) throws Exception {
		key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
		KeyPair stranger = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
		HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		web.createContext("/", exchange -> {
			byte[] body = FILES.get(exchange.getRequestURI().getPath());
			exchange.sendResponseHeaders(body == null ? 404 : 200, body == null ? -1 : body.length);
			if (body != null) exchange.getResponseBody().write(body);
			exchange.close();
		});

		GameTestSequence all = helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue(OrbitalTest.finished == 4, "other tests first"))
				.thenExecute(quietly(() -> {
					web.start();
					Updater.base = "http://127.0.0.1:" + web.getAddress().getPort() + "/";
					Updater.publicKey = Base64.getEncoder().encodeToString(key.getPublic().getEncoded());
				}));

		all = attempt(helper, all, () -> {
			config(false);
			publish("9.0.0", Core.API, jar(null), key);
		}, () -> check(builtIn() && reply.contains("autoUpdate is off"), "nothing installs while autoUpdate is off"));
		all = attempt(helper, all, () -> {
			config(true);
			publish("9.0.0", Core.API, jar(null), stranger);
		}, () -> check(builtIn() && reply.contains("failed"), "an update signed by someone else is refused"));
		all = attempt(helper, all, () -> {
			publish("9.0.0", Core.API, jar(null), key);
			FILES.put("/isocommands.jar", jar("Stasis.class"));
		}, () -> check(builtIn() && reply.contains("failed"), "a swapped-out jar is refused"));
		all = attempt(helper, all, () -> publish("1.0.0", Core.API, jar(null), key),
				() -> check(builtIn() && reply.contains("newest"), "an older version is ignored"));
		all = attempt(helper, all, () -> publish("9.0.0", Core.API + 1, jar(null), key),
				() -> check(builtIn() && reply.contains("by hand"), "an update that needs a new jar is not forced in"));
		all = attempt(helper, all, () -> publish("9.1.0", Core.API, jar("Commands.class"), key),
				() -> check(builtIn() && Core.version().equals(Core.BUILT_IN) && healWorks(helper), "an update that can't start is undone"));
		all = attempt(helper, all, () -> publish("9.2.0", Core.API, jar(null), key),
				() -> check(!builtIn() && Core.version().equals("9.2.0") && healWorks(helper)
						&& Files.exists(Updater.SAVED.resolve("update.json")), "a good update swaps in live and /i still works"));
		all = attempt(helper, all, () -> publish("9.3.0", Core.API, jar("Stasis.class"), key),
				() -> check(builtIn() && Core.version().equals(Core.BUILT_IN) && healWorks(helper)
						&& !Files.exists(Updater.SAVED.resolve("update.json")), "an update that crashes while running is removed"));
		all = attempt(helper, all, () -> publish("9.4.0", Core.API, jar(null), key),
				() -> check(!builtIn() && Core.version().equals("9.4.0"), "a fixed version installs after that"));
		all.thenExecute(quietly(() -> {
			Updater.loadSaved();
			check(!builtIn() && Core.version().equals("9.4.0"), "the update is still there after a restart");
			Files.write(Updater.SAVED.resolve("isocommands.jar"), new byte[] {1});
			LivePart before = Core.part();
			Updater.loadSaved();
			check(Core.part() == before, "a tampered saved update is ignored");
			Updater.forget("9.4.0");
			web.stop(0);
		})).thenSucceed();
	}
}
