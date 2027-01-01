import java.nio.file.*;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * java tools/Sign.java newkey KEYFILE                      makes a key and prints the public half for Updater.java
 * java tools/Sign.java KEYFILE JAR VERSION API MC OUTDIR   writes the three files a release needs
 */
class Sign {
	public static void main(String[] args) throws Exception {
		if (args[0].equals("newkey")) {
			KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
			Files.writeString(Path.of(args[1]), Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()), StandardOpenOption.CREATE_NEW);
			System.out.println(Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
			return;
		}
		byte[] jar = Files.readAllBytes(Path.of(args[1]));
		String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
		byte[] manifest = ("{\"version\":\"" + args[2] + "\",\"api\":" + args[3] + ",\"minecraft\":\"" + args[4]
				+ "\",\"sha256\":\"" + sha + "\"}\n").getBytes("UTF-8");
		PrivateKey key = KeyFactory.getInstance("Ed25519").generatePrivate(
				new PKCS8EncodedKeySpec(Base64.getDecoder().decode(Files.readString(Path.of(args[0])).trim())));
		Signature signature = Signature.getInstance("Ed25519");
		signature.initSign(key);
		signature.update(manifest);
		Path out = Files.createDirectories(Path.of(args[5]));
		Files.write(out.resolve("update.json"), manifest);
		Files.write(out.resolve("update.sig"), signature.sign());
		Files.write(out.resolve("isocommands.jar"), jar);
	}
}
