package dev.isocommands.test;

import dev.isocommands.live.Config;
import dev.isocommands.live.Live;
import dev.isocommands.live.Orbital;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

/** Starts the real game, opens a singleplayer world and plays: typed commands and real right-clicks. */
public class SingleplayerTest implements FabricClientGameTest {
	private static final Identifier HELLO = Identifier.fromNamespaceAndPath("isocommands", "hello");

	private static void check(boolean ok, String what) {
		if (!ok) throw new AssertionError("FAILED: " + what);
		System.out.println("CLIENT OK: " + what);
	}

	private static ServerPlayer player(net.minecraft.server.MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static void type(ClientGameTestContext context, String command) {
		context.runOnClient(client -> client.player.connection.sendCommand(command));
		context.waitTicks(10);
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		Orbital.nuke = true;
		writeSchematic();
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			var server = world.getServer();
			context.waitTicks(40);
			check(Live.config.uuid.isEmpty(), "no account is set");
			check(context.computeOnClient(client -> client.player.connection.getCommands().getRoot().getChild("i") != null), "/i shows up in tab-complete");

			server.runCommand("gamemode survival @a");
			server.runOnServer(s -> player(s).setHealth(4));
			type(context, "i heal");
			check(server.computeOnServer(s -> player(s).getHealth() == 20), "/i heal");

			// A perch 80 blocks up, looking down at the ground well away from it.
			server.runCommand("setblock 0 19 0 glass");
			server.runCommand("tp @a 0.5 20 0.5 0 45");
			context.waitTicks(40);
			type(context, "i orbital nuke");
			check(server.computeOnServer(s -> player(s).getMainHandItem().is(Items.FISHING_ROD)), "/i orbital nuke gives the rod");
			context.getInput().pressKey(options -> options.keyUse);
			context.waitTicks(5);
			check(server.computeOnServer(s -> Orbital.busy()), "right-click fires the rod");
			check(server.computeOnServer(s -> player(s).fishing == null), "no fishing line is cast");
			check(server.computeOnServer(s -> player(s).getMainHandItem().isEmpty()), "the rod breaks");
			check(context.computeOnClient(client -> client.player.getMainHandItem().isEmpty()), "and is gone on the player's screen");
			context.waitTicks(50);
			context.takeScreenshot("nuke-falling");
			server.waitFor(s -> !Orbital.busy(), 1200);
			context.waitTicks(40);
			context.takeScreenshot("nuke-crater");
			check(server.computeOnServer(s -> {
				int holes = 0;
				for (BlockPos pos : BlockPos.betweenClosed(-30, -61, 50, 30, -61, 110)) if (s.overworld().isEmptyBlock(pos)) holes++;
				return holes > 500;
			}), "the nuke leaves a crater");

			server.runCommand("clear @a");
			type(context, "i stasis");
			context.getInput().pressKey(options -> options.keyUse);
			context.waitTicks(20);
			check(server.computeOnServer(s -> Live.config.stasis != null && player(s).getMainHandItem().is(Items.ENDER_PEARL)), "right-click sets the stasis spot");
			check(context.computeOnClient(client -> client.player.getMainHandItem().is(Items.ENDER_PEARL)), "the pearl stays visible in hand");
			server.runCommand("item replace entity @a weapon.offhand from entity @p hotbar.1");
			server.runCommand("tp @a 200 -60 200");
			context.waitTicks(80);
			server.runCommand("damage @p 1000 minecraft:generic");
			context.waitTicks(20);
			check(server.computeOnServer(s -> player(s).isAlive() && player(s).distanceToSqr(0.5, 20, 0.5) < 9), "the totem pulls you back");
			context.takeScreenshot("stasis-return");

			server.runCommand("clear @a");
			server.runCommand("difficulty normal");
			server.runCommand("kill @e[type=!player]");
			server.runCommand("fill 185 -61 185 215 -61 215 grass_block");
			server.runCommand("tp @a 200.5 -60 200.5 0 5");
			server.runCommand("summon iron_golem 200.5 -60 212.5 {NoAI:1b,Health:1000f,attributes:[{id:\"minecraft:max_health\",base:1000}]}");
			context.waitTicks(60);
			type(context, "i heal");
			type(context, "i nulls");
			context.getInput().pressKey(options -> options.keyUse);
			context.waitTicks(4);
			check(server.computeOnServer(s -> !dev.isocommands.live.Nulls.active().isEmpty() && dev.isocommands.live.Nulls.active().size() <= 4), "blowing the horn drops the first Nulls");
			check(context.computeOnClient(client -> client.player.getMainHandItem().isEmpty()), "the horn is gone");
			context.takeScreenshot("nulls-start");
			server.waitFor(s -> dev.isocommands.live.Nulls.active().size() == 20, 500);
			check(true, "until there are 20");
			server.runCommand("tp @a 204.5 -60 207.5 facing 200.5 -59 212.5");
			context.waitTicks(20);
			context.takeScreenshot("nulls-fight");
			check(server.computeOnServer(s -> player(s).getHealth() == player(s).getMaxHealth() && dev.isocommands.live.Nulls.active().size() == 20), "they leave their owner alone");
			server.runCommand("kill @e[type=iron_golem]");
			context.waitTicks(12);
			context.takeScreenshot("nulls-leaving");
			context.waitTicks(30);
			check(server.computeOnServer(s -> dev.isocommands.live.Nulls.active().isEmpty()), "they pull their rods and disappear");
		}
		dedicatedServer(context);
	}

	/** 64x64x64 of mixed blocks, in a subfolder of Litematica's folder and nowhere on the server. Too big for one packet. */
	private static void writeSchematic() {
		try {
			var random = new java.util.Random(1);
			byte[] blocks = new byte[64 * 64 * 64];
			for (int i = 1; i < blocks.length; i++) blocks[i] = (byte) random.nextInt(4);
			var palette = new net.minecraft.nbt.CompoundTag();
			String[] names = {"stone", "dirt", "glass", "gold_block"};
			for (int i = 0; i < 4; i++) palette.putInt("minecraft:" + names[i], i);
			var root = new net.minecraft.nbt.CompoundTag();
			for (String side : new String[] {"Width", "Height", "Length"}) root.putShort(side, (short) 64);
			root.put("Palette", palette);
			root.putByteArray("BlockData", blocks);
			var folder = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("schematics/my builds");
			java.nio.file.Files.createDirectories(folder);
			net.minecraft.nbt.NbtIo.writeCompressed(root, folder.resolve("house.schem"));
			System.out.println("SCHEMATIC " + java.nio.file.Files.size(folder.resolve("house.schem")) + " bytes");
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	private static void upload(ClientGameTestContext context, TestDedicatedServerContext server) {
		String name = "my builds/house.schem";
		check(!dev.isocommands.live.Schematic.names().contains(name), "server: doesn't have the schematic itself");
		var nosy = server.computeOnServer(s -> dev.isocommands.ClientFiles.list(player(s)));
		var thief = server.computeOnServer(s -> dev.isocommands.ClientFiles.read(player(s), name));
		context.waitTicks(20);
		check(nosy.join().isEmpty() && thief.isCompletedExceptionally(), "server: can't read schematics the player didn't ask for");
		context.setScreen(() -> new net.minecraft.client.gui.screens.ChatScreen("/i schem paste ", false));
		context.waitTicks(20);
		var asked = server.computeOnServer(s -> dev.isocommands.ClientFiles.list(player(s)));
		context.waitTicks(20);
		check(asked.join().contains(name), "server: typing /i schem paste lists the player's own schematics");
		context.takeScreenshot("schematic-suggestions");
		context.setScreen(() -> null);
		server.runOnServer(s -> player(s).setPos(1000.5, 100, 1000.5));
		context.waitTicks(40);
		type(context, "i schem paste \"" + name + "\"");
		for (int i = 0; i < 60 && server.computeOnServer(s -> dev.isocommands.live.Paster.lastCorner() == null); i++) context.waitTicks(20);
		check(server.computeOnServer(s -> {
			BlockPos corner = dev.isocommands.live.Paster.lastCorner();
			return s.overworld().getBlockState(corner).is(net.minecraft.world.level.block.Blocks.STONE)
					&& !s.overworld().isEmptyBlock(corner.offset(63, 63, 63));
		}), "server: pastes a schematic from the player's own computer");
	}

	private static boolean seesCommand(ClientGameTestContext context) {
		return context.computeOnClient(client -> client.player.connection.getCommands().getRoot().getChild("i") != null);
	}

	/** Joins a real separate server with the mod in this game, then without it. */
	private static void dedicatedServer(ClientGameTestContext context) {
		String name = context.computeOnClient(client -> client.getUser().getName());
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			server.runOnServer(s -> {
				Live.config = new Config();
				Live.config.username = name;
				Live.config.allowOfflineMode = true;
			});
			try (var connection = server.connect()) {
				context.waitTicks(40);
				check(server.computeOnServer(s -> !Live.config.uuid.isEmpty()), "server: the account is locked in when joining");
				check(seesCommand(context), "server: /i shows up when this game has the mod");
				server.runOnServer(s -> player(s).setHealth(4));
				type(context, "i heal");
				check(server.computeOnServer(s -> player(s).getHealth() == 20), "server: /i heal works");
				upload(context, server);
			}
			context.runOnClient(client -> ClientPlayNetworking.unregisterGlobalReceiver(HELLO));
			try (var connection = server.connect()) {
				context.waitTicks(40);
				check(!seesCommand(context), "server: /i is hidden when this game doesn't have the mod");
				server.runOnServer(s -> player(s).setHealth(4));
				type(context, "i heal");
				check(server.computeOnServer(s -> player(s).getHealth() < 20), "server: and doesn't work");
				server.runOnServer(s -> {
					Live.config.requireClientMod = false;
					s.getCommands().sendCommands(player(s));
				});
				context.waitTicks(10);
				check(seesCommand(context), "server: requireClientMod false turns the check off");
			}
		}
	}
}
