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
		}
		dedicatedServer(context);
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
