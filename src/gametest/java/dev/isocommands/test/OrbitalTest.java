package dev.isocommands.test;

import com.mojang.authlib.GameProfile;
import dev.isocommands.live.Config;
import dev.isocommands.live.Live;
import dev.isocommands.live.Orbital;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

/** Fires each strike at solid stone, next to the original mod's version, and prints the slowest tick of each. */
public class OrbitalTest {
	private static final int TOP = 20;
	private static long tickStart;
	static double worst;
	private static double total;
	static boolean done;
	public static int finished;

	static {
		Orbital.nuke = true;
		ServerTickEvents.START_SERVER_TICK.register(server -> tickStart = System.nanoTime());
		// Last phase, so the mod's own end-of-tick work is included in the time.
		var last = net.minecraft.resources.Identifier.fromNamespaceAndPath("isocommands-test", "last");
		ServerTickEvents.END_SERVER_TICK.addPhaseOrdering(net.fabricmc.fabric.api.event.Event.DEFAULT_PHASE, last);
		ServerTickEvents.END_SERVER_TICK.register(last, server -> {
			double ms = (System.nanoTime() - tickStart) / 1e6;
			worst = Math.max(worst, ms);
			total += ms;
		});
	}

	private static BlockPos platform(ServerLevel level, BlockPos origin, int index) {
		BlockPos centre = new BlockPos(origin.getX() + 400 * (index + 1), TOP, origin.getZ());
		for (int x = -64; x <= 64; x += 16) for (int z = -64; z <= 64; z += 16) {
			level.setChunkForced((centre.getX() + x) >> 4, (centre.getZ() + z) >> 4, true);
			level.getChunk((centre.getX() + x) >> 4, (centre.getZ() + z) >> 4);
		}
		for (BlockPos pos : BlockPos.betweenClosed(centre.offset(-40, -20, -40), centre.offset(40, 0, 40))) {
			level.setBlock(pos, Blocks.STONE.defaultBlockState(), 2);
		}
		return centre;
	}

	private static int broken(ServerLevel level, BlockPos centre) {
		int count = 0;
		for (BlockPos pos : BlockPos.betweenClosed(centre.offset(-40, -20, -40), centre.offset(40, 0, 40))) {
			if (level.isEmptyBlock(pos)) count++;
		}
		return count;
	}

	private static void reset() {
		worst = 0;
		total = 0;
	}

	private static void report(String name, ServerLevel level, BlockPos centre) {
		System.out.printf("LAG %s: slowest tick %.0f ms, total %.0f ms, %d blocks broken%n", name, worst, total, broken(level, centre));
	}

	@GameTest(maxTicks = 9000)
	public void strikes(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos origin = helper.absolutePos(BlockPos.ZERO);
		BlockPos[] at = new BlockPos[4];
		for (int i = 0; i < 4; i++) at[i] = platform(level, origin, i);

		helper.runAfterDelay(60, () -> {
			reset();
			originalNuke(level, at[0]);
		});
		helper.runAfterDelay(200, () -> {
			report("original nuke", level, at[0]);
			reset();
			fireRod(level, at[1], true);
		});
		helper.runAfterDelay(700, () -> {
			report("our nuke", level, at[1]);
			if (Orbital.busy() || broken(level, at[1]) < broken(level, at[0]) * 0.7) throw new IllegalStateException("nuke did not finish");
			reset();
			originalStab(level, at[2]);
		});
		helper.runAfterDelay(740, () -> {
			report("original stab", level, at[2]);
			reset();
			fireRod(level, at[3], false);
		});
		helper.runAfterDelay(900, () -> {
			report("our stab", level, at[3]);
			if (Orbital.busy() || !level.isEmptyBlock(at[3].below(15))) throw new IllegalStateException("stab did not drill");
			reset();
			// No cooldown, so this is the worst a player can do: several rods at once.
			FakePlayer owner = FakePlayer.get(level, new GameProfile(UUID.fromString(Live.config.uuid), "OrbitalOwner"));
			for (int i = 0; i < 5; i++) {
				owner.setItemInHand(InteractionHand.MAIN_HAND, Orbital.rod(true));
				owner.setPos(at[0].getX() + 0.5, at[0].getY() + 30, at[0].getZ() + 0.5);
				owner.setXRot(90);
				UseItemCallback.EVENT.invoker().interact(owner, level, InteractionHand.MAIN_HAND);
				if (!owner.getMainHandItem().isEmpty()) throw new IllegalStateException("rod " + i + " had to wait");
			}
			int falling = level.getEntitiesOfClass(PrimedTnt.class, new net.minecraft.world.phys.AABB(at[0]).inflate(100)).size();
			if (falling < 600 || falling > 1000) throw new IllegalStateException(falling + " TNT in the air");
			System.out.println("LAG " + falling + " TNT falling for 5 nukes");
		});
		helper.runAfterDelay(2600, () -> {
			report("5 nukes at once", level, at[0]);
			if (Orbital.busy()) throw new IllegalStateException("5 nukes did not finish");
			done = true;
			finished++;
			helper.succeed();
		});
	}

	private static void fireRod(ServerLevel level, BlockPos target, boolean nuke) {
		FakePlayer owner = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "OrbitalOwner"));
		owner.setPos(target.getX() + 0.5, target.getY() + 30, target.getZ() + 0.5);
		owner.setXRot(90);
		owner.setItemInHand(InteractionHand.MAIN_HAND, Orbital.rod(nuke));
		Live.config = new Config();
		Live.config.allowOfflineMode = true;
		Live.config.requireClientMod = false;
		if (UseItemCallback.EVENT.invoker().interact(owner, level, InteractionHand.MAIN_HAND) != InteractionResult.PASS || Orbital.busy()) {
			throw new IllegalStateException("someone else could fire the rod");
		}
		Live.config.uuid = owner.getUUID().toString();
		UseItemCallback.EVENT.invoker().interact(owner, level, InteractionHand.MAIN_HAND);
		if (!Orbital.busy()) throw new IllegalStateException("rod did not fire");
		if (!owner.getMainHandItem().isEmpty()) throw new IllegalStateException("rod did not break");
	}

	// The two methods below are Equitice's originals (MIT), kept only for comparison.
	private static void originalNuke(ServerLevel level, BlockPos pos) {
		for (int radius = 0; radius <= 30; radius += 3) {
			int count = Math.max(1, (int) (radius * 2 * Math.PI));
			for (int i = 0; i < count; i++) {
				double angle = 2 * Math.PI * i / count + (Math.random() - 0.5) * radius / 10.0 * 0.3;
				double speed = radius * 0.05 + (Math.random() - 0.5) * radius / 10.0 * 0.02;
				PrimedTnt tnt = new PrimedTnt(level, pos.getX() + 0.5, pos.getY() + 60, pos.getZ() + 0.5, null);
				tnt.setFuse(80);
				tnt.setDeltaMovement(Math.cos(angle) * speed, 0, Math.sin(angle) * speed);
				level.addFreshEntity(tnt);
			}
		}
	}

	private static void originalStab(ServerLevel level, BlockPos pos) {
		java.util.List<Integer> solid = new java.util.ArrayList<>();
		for (int y = level.getMaxY(); y > level.getMinY(); y--) {
			if (!level.isEmptyBlock(new BlockPos(pos.getX(), y, pos.getZ()))) solid.add(y);
		}
		for (int y : solid) level.explode(null, pos.getX() + 0.5, y, pos.getZ() + 0.5, 4, false, Level.ExplosionInteraction.TNT);
	}
}
