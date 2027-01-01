package dev.isocommands.live;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Orbital strikes, adapted from Simple Orbital Strike by Equitice (MIT, see LICENSE_SimpleOrbitalStrike).
 * The original explodes about 1000 TNT (nuke) or one blast per block (stab) in a single tick. Here the
 * falling TNT is only for show, and the real blasts run from a queue with a time limit per tick.
 */
public final class Orbital {
	/** Only in the copy made by tools/nuke_copy.py. Live updates keep whichever one is installed. */
	public static boolean nuke = FabricLoader.getInstance().getModContainer("isocommands").orElseThrow()
			.getMetadata().containsCustomValue("isocommands:nuke");
	private static final String TAG = "iso_orbital";
	private static final int AIM_RANGE = 256;
	private static final int DROP_HEIGHT = 60;
	private static final int FALL_TICKS = 70;
	private static final int STAB_DELAY = 20;
	/** Falling TNT in the air at once, over all strikes. Firing many rods quickly must not flood the server. */
	private static final int MAX_SHOW = 1000;

	private record Strike(int tick, ServerLevel level, BlockPos pos, boolean nuke, List<PrimedTnt> show) {}
	/** SURFACE as y means "wherever the ground is when this goes off", so later passes dig deeper. */
	private record Blast(ServerLevel level, int x, int y, int z, float power) {}
	private static final int SURFACE = Integer.MIN_VALUE;
	private static final int NUKE_PASSES = 3;
	private static final int NUKE_SPACING = 4;
	private static final float NUKE_POWER = 8;
	private static final float STAB_POWER = 5;

	private static final List<Strike> STRIKES = new ArrayList<>();
	private static final Deque<Blast> BLASTS = new ArrayDeque<>();

	public static ItemStack rod(boolean nuke) {
		ItemStack rod = new ItemStack(Items.FISHING_ROD);
		CompoundTag tag = new CompoundTag();
		tag.putString(TAG, nuke ? "nuke" : "stab");
		rod.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
		BoostedItems.markSpecial(rod);
		rod.set(DataComponents.CUSTOM_NAME, Component.literal(nuke ? "Orbital Nuke" : "Orbital Stab"));
		rod.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		return rod;
	}

	/** Returns false if this is an ordinary item, so it should behave normally. */
	static boolean use(ServerPlayer player, ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (!stack.is(Items.FISHING_ROD) || data == null) return false;
		String type = data.copyTag().getString(TAG).orElse("");
		if (type.isEmpty() || type.equals("nuke") && !nuke) return false;

		HitResult hit = player.pick(AIM_RANGE, 1, false);
		String reply;
		if (hit.getType() != HitResult.Type.BLOCK) {
			reply = "Aim at a block";
		} else {
			EquipmentSlot hand = stack == player.getMainHandItem() ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND;
			player.onEquippedItemBroken(stack, hand); // the normal break sound and pieces
			stack.shrink(1);
			strike(player.level(), ((BlockHitResult) hit).getBlockPos(), type.equals("nuke"));
			reply = "Strike incoming";
		}
		player.sendSystemMessage(Component.literal(reply), true);
		return true;
	}

	public static void strike(ServerLevel level, BlockPos pos, boolean nuke) {
		List<PrimedTnt> show = nuke ? dropShowTnt(level, pos) : List.of();
		STRIKES.add(new Strike(level.getServer().getTickCount() + (nuke ? FALL_TICKS : STAB_DELAY), level, pos, nuke, show));
	}

	public static boolean busy() {
		return !STRIKES.isEmpty() || !BLASTS.isEmpty();
	}

	static void clear() {
		STRIKES.clear();
		BLASTS.clear();
	}

	static void tick(MinecraftServer server) {
		if (!busy()) return;
		STRIKES.removeIf(strike -> {
			if (server.getTickCount() < strike.tick) return false;
			strike.show.forEach(PrimedTnt::discard);
			if (strike.nuke) queueNuke(strike.level, strike.pos); else queueStab(strike.level, strike.pos);
			return true;
		});

		// Always at least one, then as many as fit in the time limit. The rest wait for the next tick.
		long deadline = System.nanoTime() + Math.clamp(Live.config.orbitalMsPerTick, 1, 40) * 1_000_000L;
		while (!BLASTS.isEmpty()) {
			Blast blast = BLASTS.poll();
			explode(blast);
			if (System.nanoTime() >= deadline) break;
		}
	}

	private static void explode(Blast blast) {
		ServerLevel level = blast.level;
		if (!level.hasChunk(blast.x >> 4, blast.z >> 4)) return; // loading chunks here would freeze the server
		int y = blast.y == SURFACE ? level.getHeight(Heightmap.Types.MOTION_BLOCKING, blast.x, blast.z) : blast.y;
		if (y <= level.getMinY()) return;
		level.explode(null, blast.x + 0.5, y, blast.z + 0.5, blast.power, Level.ExplosionInteraction.TNT);
	}

	private static int rings() {
		return Math.clamp(Live.config.nukeRings, 1, 15);
	}

	/** One falling ring for each ring of blasts. */
	private static List<PrimedTnt> dropShowTnt(ServerLevel level, BlockPos pos) {
		List<PrimedTnt> show = new ArrayList<>();
		int room = MAX_SHOW - STRIKES.stream().mapToInt(strike -> strike.show.size()).sum();
		for (int ring = 1; ring <= rings(); ring++) {
			int count = ring * 12;
			if (show.size() + count > room) break;
			double speed = ring * NUKE_SPACING * 0.05;
			for (int i = 0; i < count; i++) {
				double angle = 2 * Math.PI * i / count;
				PrimedTnt tnt = new PrimedTnt(level, pos.getX() + 0.5, pos.getY() + DROP_HEIGHT, pos.getZ() + 0.5, null);
				tnt.setFuse(FALL_TICKS + 20); // removed before it can go off
				tnt.setDeltaMovement(Math.cos(angle) * speed, 0, Math.sin(angle) * speed);
				level.addFreshEntity(tnt);
				show.add(tnt);
			}
		}
		return show;
	}

	/** Each pass goes from the centre outwards, so it spreads like a shockwave. */
	private static void queueNuke(ServerLevel level, BlockPos pos) {
		for (int pass = 0; pass < NUKE_PASSES; pass++) {
			BLASTS.add(new Blast(level, pos.getX(), SURFACE, pos.getZ(), NUKE_POWER));
			for (int ring = 1; ring <= rings(); ring++) {
				int radius = ring * NUKE_SPACING;
				int count = (int) (2 * Math.PI * radius / NUKE_SPACING);
				for (int i = 0; i < count; i++) {
					double angle = 2 * Math.PI * i / count;
					BLASTS.add(new Blast(level, pos.getX() + (int) Math.round(Math.cos(angle) * radius), SURFACE,
							pos.getZ() + (int) Math.round(Math.sin(angle) * radius), NUKE_POWER));
				}
			}
		}
	}

	/** Drills straight down through every solid block. */
	private static void queueStab(ServerLevel level, BlockPos pos) {
		if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return;
		for (int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ()); y > level.getMinY(); y--) {
			if (!level.isEmptyBlock(new BlockPos(pos.getX(), y, pos.getZ()))) {
				BLASTS.add(new Blast(level, pos.getX(), y, pos.getZ(), STAB_POWER));
			}
		}
	}
}
