package dev.isocommands.live;

import com.mojang.datafixers.DSL;
import com.mojang.serialization.Dynamic;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

/** Blocks read from a .litematic, .schem (Sponge) or .nbt (structure block) file. Entities are not read. */
public final class Schematic {
	public static final Path FOLDER = FabricLoader.getInstance().getConfigDir().resolve("isocommands").resolve("schematics");
	static final int NOTHING = -1;
	private static final List<String> TYPES = List.of(".litematic", ".schem", ".nbt");
	private static final long MAX_BYTES = 256L << 20;

	final int sizeX, sizeY, sizeZ;
	/** Block state ids, or NOTHING where the world is left alone. */
	final int[] states;
	final Map<Integer, CompoundTag> blockEntities = new HashMap<>();
	/** Blocks that don't exist in this version, or aren't allowed (command blocks and the like). */
	int skipped;

	Schematic(int sizeX, int sizeY, int sizeZ) throws IOException {
		long volume = (long) sizeX * sizeY * sizeZ;
		if (sizeX < 1 || sizeY < 1 || sizeZ < 1 || sizeX > 4096 || sizeY > 4096 || sizeZ > 4096) throw new IOException("bad size");
		if (volume > Live.config.maxPasteVolume) {
			throw new IOException("too big: " + volume + " blocks, the limit is " + Live.config.maxPasteVolume);
		}
		this.sizeX = sizeX;
		this.sizeY = sizeY;
		this.sizeZ = sizeZ;
		states = new int[(int) volume];
		Arrays.fill(states, NOTHING);
	}

	int index(int x, int y, int z) {
		return (y * sizeZ + z) * sizeX + x;
	}

	private int checkedIndex(int x, int y, int z) throws IOException {
		if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) throw new IOException("block outside the schematic");
		return index(x, y, z);
	}

	public static List<String> names() {
		try (Stream<Path> files = Files.list(FOLDER)) {
			return files.filter(Files::isRegularFile).map(file -> file.getFileName().toString())
					.filter(name -> TYPES.stream().anyMatch(name::endsWith)).sorted().toList();
		} catch (IOException e) {
			return List.of();
		}
	}

	/** Slow for big files, so call it off the server thread. */
	public static Schematic load(String name, Rotation rotation, boolean air) throws IOException {
		// Only names from the folder listing, so "../" can't reach other files.
		if (!names().contains(name)) throw new IOException("no schematic called " + name);
		return read(name, Files.readAllBytes(FOLDER.resolve(name)), rotation, air);
	}

	static Schematic read(String name, byte[] file, Rotation rotation, boolean air) throws IOException {
		CompoundTag root = NbtIo.readCompressed(new ByteArrayInputStream(file), NbtAccounter.create(MAX_BYTES));
		Schematic schematic = name.endsWith(".litematic") ? litematic(root) : name.endsWith(".schem") ? sponge(root) : structure(root);
		if (!air) {
			for (int i = 0; i < schematic.states.length; i++) {
				if (schematic.states[i] != NOTHING && Block.stateById(schematic.states[i]).isAir()) schematic.states[i] = NOTHING;
			}
		}
		return rotation == Rotation.NONE ? schematic : schematic.rotate(rotation);
	}

	private static Schematic litematic(CompoundTag root) throws IOException {
		int version = root.getIntOr("MinecraftDataVersion", 0);
		CompoundTag regions = root.getCompoundOrEmpty("Regions");
		int[] min = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
		int[] max = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		for (String key : regions.keySet()) {
			int[] corner = corner(regions.getCompoundOrEmpty(key));
			int[] size = size(regions.getCompoundOrEmpty(key));
			for (int i = 0; i < 3; i++) {
				min[i] = Math.min(min[i], corner[i]);
				max[i] = Math.max(max[i], corner[i] + size[i]);
			}
		}
		if (regions.keySet().isEmpty()) throw new IOException("no regions in this file");
		Schematic out = new Schematic(max[0] - min[0], max[1] - min[1], max[2] - min[2]);

		for (String key : regions.keySet()) {
			CompoundTag region = regions.getCompoundOrEmpty(key);
			int[] corner = corner(region);
			int[] size = size(region);
			int dx = corner[0] - min[0], dy = corner[1] - min[1], dz = corner[2] - min[2];
			ListTag paletteTag = region.getListOrEmpty("BlockStatePalette");
			int[] palette = new int[paletteTag.size()];
			for (int i = 0; i < palette.length; i++) palette[i] = state(paletteTag.getCompoundOrEmpty(i), version);

			long[] data = region.getLongArray("BlockStates").orElseThrow(() -> new IOException("no blocks in this file"));
			int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.length - 1));
			long mask = (1L << bits) - 1;
			long bit = 0;
			for (int y = 0; y < size[1]; y++) for (int z = 0; z < size[2]; z++) for (int x = 0; x < size[0]; x++, bit += bits) {
				int word = (int) (bit >>> 6);
				int shift = (int) (bit & 63);
				if (word >= data.length || (shift + bits > 64 && word + 1 >= data.length)) throw new IOException("file is cut off");
				long value = data[word] >>> shift;
				if (shift + bits > 64) value |= data[word + 1] << (64 - shift);
				out.set(x + dx, y + dy, z + dz, palette, (int) (value & mask));
			}
			for (CompoundTag tag : region.getListOrEmpty("TileEntities").compoundStream().toList()) {
				out.blockEntity(tag.getIntOr("x", 0) + dx, tag.getIntOr("y", 0) + dy, tag.getIntOr("z", 0) + dz, tag, version);
			}
		}
		return out;
	}

	private static int[] size(CompoundTag region) {
		CompoundTag size = region.getCompoundOrEmpty("Size");
		return new int[] {Math.abs(size.getIntOr("x", 0)), Math.abs(size.getIntOr("y", 0)), Math.abs(size.getIntOr("z", 0))};
	}

	/** Sizes can be negative, meaning the region extends backwards from its position. */
	private static int[] corner(CompoundTag region) {
		CompoundTag position = region.getCompoundOrEmpty("Position");
		CompoundTag size = region.getCompoundOrEmpty("Size");
		int[] corner = new int[3];
		String[] axes = {"x", "y", "z"};
		for (int i = 0; i < 3; i++) {
			int length = size.getIntOr(axes[i], 0);
			corner[i] = position.getIntOr(axes[i], 0) + (length < 0 ? length + 1 : 0);
		}
		return corner;
	}

	private static Schematic sponge(CompoundTag root) throws IOException {
		CompoundTag main = root.getCompound("Schematic").orElse(root);
		int version = main.getIntOr("DataVersion", 0);
		Schematic out = new Schematic(main.getShortOr("Width", (short) 0) & 0xFFFF,
				main.getShortOr("Height", (short) 0) & 0xFFFF, main.getShortOr("Length", (short) 0) & 0xFFFF);
		CompoundTag blocks = main.getCompound("Blocks").orElse(main); // version 3 nests these
		CompoundTag paletteTag = blocks.getCompoundOrEmpty("Palette");
		int[] palette = new int[paletteTag.keySet().size()];
		for (String key : paletteTag.keySet()) {
			int id = paletteTag.getIntOr(key, -1);
			if (id < 0 || id >= palette.length) throw new IOException("bad palette");
			palette[id] = state(parseName(key), version);
		}

		byte[] data = blocks.getByteArray("Data").or(() -> blocks.getByteArray("BlockData"))
				.orElseThrow(() -> new IOException("no blocks in this file"));
		int at = 0;
		for (int y = 0; y < out.sizeY; y++) for (int z = 0; z < out.sizeZ; z++) for (int x = 0; x < out.sizeX; x++) {
			int value = 0;
			for (int shift = 0; ; shift += 7) {
				if (at >= data.length || shift > 28) throw new IOException("file is cut off");
				byte part = data[at++];
				value |= (part & 0x7F) << shift;
				if (part >= 0) break;
			}
			out.set(x, y, z, palette, value);
		}
		for (CompoundTag tag : blocks.getListOrEmpty("BlockEntities").compoundStream().toList()) {
			int[] pos = tag.getIntArray("Pos").orElse(new int[0]);
			if (pos.length != 3) continue;
			CompoundTag content = tag.getCompound("Data").orElse(tag).copy();
			content.putString("id", tag.getStringOr("Id", ""));
			out.blockEntity(pos[0], pos[1], pos[2], content, version);
		}
		return out;
	}

	private static Schematic structure(CompoundTag root) throws IOException {
		int version = root.getIntOr("DataVersion", 0);
		ListTag size = root.getListOrEmpty("size");
		Schematic out = new Schematic(size.getIntOr(0, 0), size.getIntOr(1, 0), size.getIntOr(2, 0));
		ListTag paletteTag = root.getList("palette").orElseGet(() ->
				root.getListOrEmpty("palettes").get(0) instanceof ListTag first ? first : new ListTag());
		int[] palette = new int[paletteTag.size()];
		for (int i = 0; i < palette.length; i++) palette[i] = state(paletteTag.getCompoundOrEmpty(i), version);
		for (CompoundTag block : root.getListOrEmpty("blocks").compoundStream().toList()) {
			ListTag pos = block.getListOrEmpty("pos");
			int x = pos.getIntOr(0, 0), y = pos.getIntOr(1, 0), z = pos.getIntOr(2, 0);
			out.checkedIndex(x, y, z);
			out.set(x, y, z, palette, block.getIntOr("state", 0));
			CompoundTag content = block.getCompoundOrEmpty("nbt");
			if (!content.keySet().isEmpty()) out.blockEntity(x, y, z, content, version);
		}
		return out;
	}

	private static final int BLOCKED = -2;

	private void set(int x, int y, int z, int[] palette, int id) throws IOException {
		if (id < 0 || id >= palette.length) throw new IOException("bad block number");
		if (palette[id] == BLOCKED) skipped++;
		else if (palette[id] != NOTHING) states[index(x, y, z)] = palette[id];
	}

	private void blockEntity(int x, int y, int z, CompoundTag tag, int version) throws IOException {
		CompoundTag copy = tag.copy();
		for (String key : List.of("x", "y", "z", "Pos", "Id")) copy.remove(key);
		blockEntities.put(checkedIndex(x, y, z), update(References.BLOCK_ENTITY, copy, version));
	}

	/** "minecraft:oak_stairs[facing=east]" to the form block states are saved in. */
	private static CompoundTag parseName(String text) {
		CompoundTag tag = new CompoundTag();
		int bracket = text.indexOf('[');
		tag.putString("Name", bracket < 0 ? text : text.substring(0, bracket));
		if (bracket >= 0) {
			CompoundTag properties = new CompoundTag();
			for (String pair : text.substring(bracket + 1, text.length() - 1).split(",")) {
				String[] parts = pair.split("=", 2);
				if (parts.length == 2) properties.putString(parts[0], parts[1]);
			}
			tag.put("Properties", properties);
		}
		return tag;
	}

	private static int state(CompoundTag tag, int version) {
		CompoundTag fixed = update(References.BLOCK_STATE, tag.copy(), version);
		// 26.3 renamed these two.
		if (!fixed.contains("id") && fixed.contains("Name")) fixed.put("id", fixed.get("Name"));
		if (!fixed.contains("properties") && fixed.contains("Properties")) fixed.put("properties", fixed.get("Properties"));
		String id = fixed.getStringOr("id", "");
		if (id.equals("minecraft:structure_void")) return NOTHING;
		BlockState state = NbtUtils.readBlockState(BuiltInRegistries.BLOCK, fixed);
		boolean unknown = state.isAir() && !id.endsWith("air");
		// Command blocks would let a downloaded file run commands as the server.
		return unknown || state.getBlock() instanceof GameMasterBlock ? BLOCKED : Block.getId(state);
	}

	/** Converts data saved by an older Minecraft version. */
	private static CompoundTag update(DSL.TypeReference type, CompoundTag tag, int version) {
		int current = SharedConstants.getCurrentVersion().dataVersion().version();
		if (version <= 0 || version >= current) return tag;
		Tag fixed = DataFixers.getDataFixer().update(type, new Dynamic<Tag>(NbtOps.INSTANCE, tag), version, current).getValue();
		return fixed instanceof CompoundTag compound ? compound : tag;
	}

	private Schematic rotate(Rotation rotation) throws IOException {
		boolean swap = rotation != Rotation.CLOCKWISE_180;
		Schematic out = new Schematic(swap ? sizeZ : sizeX, sizeY, swap ? sizeX : sizeZ);
		out.skipped = skipped;
		for (int y = 0; y < sizeY; y++) for (int z = 0; z < sizeZ; z++) for (int x = 0; x < sizeX; x++) {
			int from = index(x, y, z);
			int to = switch (rotation) {
				case CLOCKWISE_90 -> out.index(sizeZ - 1 - z, y, x);
				case CLOCKWISE_180 -> out.index(sizeX - 1 - x, y, sizeZ - 1 - z);
				default -> out.index(z, y, sizeX - 1 - x);
			};
			if (states[from] != NOTHING) out.states[to] = Block.getId(Block.stateById(states[from]).rotate(rotation));
			CompoundTag tag = blockEntities.get(from);
			if (tag != null) out.blockEntities.put(to, tag);
		}
		return out;
	}
}
