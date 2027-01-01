package dev.isocommands.live;

import dev.isocommands.ClientFiles;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;

/** Places one schematic at a time, chunk by chunk, with a time limit per tick. */
public final class Paster {
	// No neighbour updates, drops or physics, so torches stay put and replaced chests don't spill.
	private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

	private static Job job;
	private static Job lastPaste;
	private static boolean loading;
	/** Goes up with every load or cancel, so a cancelled one that arrives late is ignored. */
	private static int loadId;

	private static final class Job {
		final ServerLevel level;
		final BlockPos origin;
		final Schematic blocks;
		final Schematic before; // null for an undo
		final ServerPlayer player;
		final String name;
		int chunkX, chunkZ;
		int cursor;
		int placed;
		int waited;

		Job(ServerLevel level, BlockPos origin, Schematic blocks, Schematic before, ServerPlayer player, String name) {
			this.level = level;
			this.origin = origin;
			this.blocks = blocks;
			this.before = before;
			this.player = player;
			this.name = name;
			chunkX = origin.getX() >> 4;
			chunkZ = origin.getZ() >> 4;
		}
	}

	public static boolean busy() {
		return loading || job != null;
	}

	public static String paste(ServerPlayer player, String name, Rotation rotation, boolean air) {
		if (busy()) return "Still busy with the last one, or use cancel";
		loading = true;
		int id = ++loadId;
		ServerLevel level = player.level();
		BlockPos origin = player.blockPosition();
		CompletableFuture<byte[]> upload = canUpload(player) ? ClientFiles.read(player, name) : CompletableFuture.completedFuture(new byte[0]);
		upload.thenApplyAsync(file -> {
			try {
				Schematic blocks = file.length == 0 ? Schematic.load(name, rotation, air) : Schematic.read(name, file, rotation, air);
				return new Job(level, origin, blocks, new Schematic(blocks.sizeX, blocks.sizeY, blocks.sizeZ), player, name);
			} catch (IOException e) {
				throw new IllegalStateException(e.getMessage(), e);
			}
		}, Util.backgroundExecutor()).whenCompleteAsync((loaded, error) -> {
			if (!loading || id != loadId) return; // cancelled meanwhile
			loading = false;
			if (error != null) {
				Throwable cause = error.getCause() == null ? error : error.getCause();
				tell(player, "Couldn't load " + name + ": " + (cause instanceof TimeoutException ? "your game took too long to send it" : cause.getMessage()));
				return;
			}
			job = loaded;
			tell(player, "Pasting " + name + " (" + loaded.blocks.sizeX + "x" + loaded.blocks.sizeY + "x" + loaded.blocks.sizeZ + ")");
		}, level.getServer());
		return "Loading " + name;
	}

	static boolean canUpload(ServerPlayer player) {
		return Live.config.allowSchematicUploads && ClientFiles.canAsk(player);
	}

	/** Where the last finished paste starts, or null. */
	public static BlockPos lastCorner() {
		return lastPaste == null ? null : lastPaste.origin;
	}

	public static String undo(ServerPlayer player) {
		if (busy()) return "Still pasting, use cancel first";
		if (lastPaste == null || !mayTouch(player, lastPaste)) return "Nothing to undo";
		job = new Job(lastPaste.level, lastPaste.origin, lastPaste.before, null, player, lastPaste.name);
		lastPaste = null;
		return "Undoing " + job.name;
	}

	/** Your own paste, or anyone's for the main player. */
	private static boolean mayTouch(ServerPlayer player, Job job) {
		return Live.isMain(player) || job.player.getUUID().equals(player.getUUID());
	}

	public static String cancel(ServerPlayer player) {
		if (!busy()) return "Nothing is being pasted";
		if (job != null && !mayTouch(player, job)) return "Someone else is pasting";
		loading = false;
		if (job != null && job.before != null) lastPaste = job;
		job = null;
		return "Stopped. Undo removes what was already placed";
	}

	static void clear() {
		job = null;
		lastPaste = null;
		loading = false;
	}

	static void tick(MinecraftServer server) {
		if (job == null) return;
		long deadline = System.nanoTime() + Math.clamp(Live.config.pasteMsPerTick, 1, 40) * 1_000_000L;
		while (System.nanoTime() < deadline) {
			if (!ready()) return;
			if (!placeChunk(deadline)) return;
			if (!nextChunk()) {
				finish();
				return;
			}
		}
	}

	/** Loads chunks in the background instead of freezing the server on them. */
	private static boolean ready() {
		if (job.level.getChunkSource().getChunkNow(job.chunkX, job.chunkZ) != null) {
			job.waited = 0;
			return true;
		}
		if (job.waited++ % 100 == 0) {
			job.level.getChunkSource().addTicketWithRadius(TicketType.PORTAL, new ChunkPos(job.chunkX, job.chunkZ), 0);
		}
		return false;
	}

	/** Returns false if it ran out of time. job.cursor remembers where it was. */
	private static boolean placeChunk(long deadline) {
		Schematic blocks = job.blocks;
		int x0 = Math.max(0, SectionPos.sectionToBlockCoord(job.chunkX) - job.origin.getX());
		int z0 = Math.max(0, SectionPos.sectionToBlockCoord(job.chunkZ) - job.origin.getZ());
		int width = Math.min(blocks.sizeX, SectionPos.sectionToBlockCoord(job.chunkX) + 16 - job.origin.getX()) - x0;
		int length = Math.min(blocks.sizeZ, SectionPos.sectionToBlockCoord(job.chunkZ) + 16 - job.origin.getZ()) - z0;
		int total = width * length * blocks.sizeY;
		for (; job.cursor < total; job.cursor++) {
			if ((job.cursor & 63) == 63 && System.nanoTime() >= deadline) {
				job.cursor++;
				place(x0, z0, width, length, job.cursor - 1);
				return false;
			}
			place(x0, z0, width, length, job.cursor);
		}
		job.cursor = 0;
		return true;
	}

	private static void place(int x0, int z0, int width, int length, int cursor) {
		int x = x0 + cursor % width;
		int z = z0 + cursor / width % length;
		int y = cursor / width / length;
		int index = job.blocks.index(x, y, z);
		if (job.blocks.states[index] == Schematic.NOTHING) return;
		BlockPos pos = job.origin.offset(x, y, z);
		ServerLevel level = job.level;
		if (pos.getY() < level.getMinY() || pos.getY() > level.getMaxY()) return;

		if (job.before != null) {
			job.before.states[index] = Block.getId(level.getBlockState(pos));
			BlockEntity old = level.getBlockEntity(pos);
			if (old != null) job.before.blockEntities.put(index, old.saveWithFullMetadata(level.registryAccess()));
		}
		BlockState state = Block.stateById(job.blocks.states[index]);
		level.setBlock(pos, state, FLAGS);
		job.placed++;

		CompoundTag data = job.blocks.blockEntities.get(index);
		BlockEntity entity = data == null ? null : level.getBlockEntity(pos);
		if (entity != null && (job.before == null || safe(entity, data))) {
			entity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
			entity.setChanged();
			level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
		}
	}

	/** Signs, lecterns and spawners can hide commands, so those only load when they clearly have none. */
	private static boolean safe(BlockEntity entity, CompoundTag data) {
		if (!entity.getType().onlyOpCanSetNbt()) return true;
		String text = data.toString().toLowerCase(java.util.Locale.ROOT);
		return !text.contains("click") && !text.contains("command");
	}

	private static boolean nextChunk() {
		if (++job.chunkX <= (job.origin.getX() + job.blocks.sizeX - 1) >> 4) return true;
		job.chunkX = job.origin.getX() >> 4;
		return ++job.chunkZ <= (job.origin.getZ() + job.blocks.sizeZ - 1) >> 4;
	}

	private static void finish() {
		boolean undo = job.before == null;
		String text = (undo ? "Undid " : "Pasted ") + job.name + ": " + job.placed + " blocks";
		if (job.blocks.skipped > 0) text += ", skipped " + job.blocks.skipped + " unknown or blocked";
		tell(job.player, text);
		if (!undo) lastPaste = job;
		job = null;
	}

	private static void tell(ServerPlayer player, String text) {
		player.sendSystemMessage(Component.literal(text));
	}
}
