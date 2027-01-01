package dev.isocommands.test;

import com.mojang.authlib.GameProfile;
import dev.isocommands.live.Paster;
import dev.isocommands.live.Schematic;
import java.io.IOException;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Files are written as Minecraft 1.20.1 would, so this also covers converting old schematics. */
public class SchematicTest {
	private static final int V1_20_1 = 3465;
	// Along x: stone, old short grass, stairs facing east, chest with 5 diamonds, command block.
	private static final String[] NAMES = {"minecraft:stone", "minecraft:grass", "minecraft:oak_stairs", "minecraft:chest", "minecraft:command_block"};
	private static double worst;
	private static long start;

	static {
		ServerTickEvents.START_SERVER_TICK.register(server -> start = System.nanoTime());
		// Last phase, so the mod's own end-of-tick work is included in the time.
		var last = net.minecraft.resources.Identifier.fromNamespaceAndPath("isocommands-test", "last");
		ServerTickEvents.END_SERVER_TICK.addPhaseOrdering(net.fabricmc.fabric.api.event.Event.DEFAULT_PHASE, last);
		ServerTickEvents.END_SERVER_TICK.register(last, server -> worst = Math.max(worst, (System.nanoTime() - start) / 1e6));
	}

	private static void check(boolean ok, String what) {
		if (!ok) throw new IllegalStateException("FAILED: " + what);
	}

	private static CompoundTag chest() {
		CompoundTag item = new CompoundTag();
		item.putByte("Slot", (byte) 0);
		item.putString("id", "minecraft:diamond");
		item.putByte("Count", (byte) 5);
		ListTag items = new ListTag();
		items.add(item);
		CompoundTag chest = new CompoundTag();
		chest.put("Items", items);
		return chest;
	}

	private static ListTag palette() {
		ListTag palette = new ListTag();
		for (String name : NAMES) {
			CompoundTag tag = new CompoundTag();
			tag.putString("Name", name);
			if (name.endsWith("stairs")) {
				CompoundTag properties = new CompoundTag();
				properties.putString("facing", "east");
				tag.put("Properties", properties);
			}
			palette.add(tag);
		}
		return palette;
	}

	private static CompoundTag xyz(int x, int y, int z) {
		CompoundTag tag = new CompoundTag();
		tag.putInt("x", x);
		tag.putInt("y", y);
		tag.putInt("z", z);
		return tag;
	}

	private static ListTag ints(int... values) {
		ListTag list = new ListTag();
		for (int value : values) list.add(IntTag.valueOf(value));
		return list;
	}

	private static void write(String name, CompoundTag tag) throws IOException {
		NbtIo.writeCompressed(tag, Schematic.FOLDER.resolve(name));
	}

	private static void writeFiles() throws IOException {
		CompoundTag region = new CompoundTag();
		region.put("Position", xyz(4, 0, 0));
		region.put("Size", xyz(-5, 1, 1)); // negative size, like a selection made backwards
		region.put("BlockStatePalette", palette());
		long bits = 0;
		for (int i = 0; i < 5; i++) bits |= (long) i << (3 * i);
		region.putLongArray("BlockStates", new long[] {bits});
		CompoundTag tile = chest();
		tile.putString("id", "minecraft:chest");
		tile.merge(xyz(3, 0, 0));
		ListTag tiles = new ListTag();
		tiles.add(tile);
		region.put("TileEntities", tiles);
		CompoundTag regions = new CompoundTag();
		regions.put("main", region);
		CompoundTag litematic = new CompoundTag();
		litematic.putInt("MinecraftDataVersion", V1_20_1);
		litematic.put("Regions", regions);
		write("test.litematic", litematic);

		for (int version = 2; version <= 3; version++) {
			CompoundTag main = new CompoundTag();
			main.putInt("Version", version);
			main.putInt("DataVersion", V1_20_1);
			main.putShort("Width", (short) 5);
			main.putShort("Height", (short) 1);
			main.putShort("Length", (short) 1);
			CompoundTag palette = new CompoundTag();
			for (int i = 0; i < 5; i++) palette.putInt(NAMES[i] + (i == 2 ? "[facing=east]" : ""), i);
			CompoundTag entity = version == 2 ? chest() : new CompoundTag();
			if (version == 3) entity.put("Data", chest());
			entity.putString("Id", "minecraft:chest");
			entity.putIntArray("Pos", new int[] {3, 0, 0});
			ListTag entities = new ListTag();
			entities.add(entity);
			CompoundTag blocks = version == 2 ? main : new CompoundTag();
			blocks.put("Palette", palette);
			blocks.putByteArray(version == 2 ? "BlockData" : "Data", new byte[] {0, 1, 2, 3, 4});
			blocks.put("BlockEntities", entities);
			CompoundTag root = main;
			if (version == 3) {
				main.put("Blocks", blocks);
				root = new CompoundTag();
				root.put("Schematic", main);
			}
			write("test v" + version + ".schem", root);
		}

		ListTag blocks = new ListTag();
		for (int i = 0; i < 5; i++) {
			CompoundTag block = new CompoundTag();
			block.put("pos", ints(i, 0, 0));
			block.putInt("state", i);
			if (i == 3) {
				CompoundTag nbt = chest();
				nbt.putString("id", "minecraft:chest");
				block.put("nbt", nbt);
			}
			blocks.add(block);
		}
		CompoundTag structure = new CompoundTag();
		structure.putInt("DataVersion", V1_20_1);
		structure.put("size", ints(5, 1, 1));
		structure.put("palette", palette());
		structure.put("blocks", blocks);
		write("test.nbt", structure);

		CompoundTag big = new CompoundTag();
		big.putInt("DataVersion", V1_20_1);
		big.putShort("Width", (short) 128);
		big.putShort("Height", (short) 40);
		big.putShort("Length", (short) 128);
		CompoundTag palette = new CompoundTag();
		palette.putInt("minecraft:stone", 0);
		palette.putInt("minecraft:glass", 1);
		big.put("Palette", palette);
		byte[] data = new byte[128 * 40 * 128];
		for (int i = 0; i < data.length; i++) data[i] = (byte) (i % 3 == 0 ? 1 : 0);
		big.putByteArray("BlockData", data);
		write("big.schem", big);
	}

	private static BlockPos standAt(FakePlayer player, GameTestHelper helper, int x) {
		BlockPos pos = new BlockPos(helper.absolutePos(BlockPos.ZERO).getX() + x, 100, helper.absolutePos(BlockPos.ZERO).getZ() - 1000);
		player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
		return pos;
	}

	@GameTest(maxTicks = 9000)
	public void schematics(GameTestHelper helper) throws IOException {
		writeFiles();
		ServerLevel level = helper.getLevel();
		FakePlayer player = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "Paster"));
		String[] files = {"test.litematic", "test v2.schem", "test v3.schem", "test.nbt"};
		check(Schematic.names().containsAll(java.util.List.of(files)), "list");
		try {
			Schematic.load("../isocommands.json", Rotation.NONE, false);
			throw new IllegalStateException("FAILED: read a file outside the folder");
		} catch (IOException expected) {
		}

		var sequence = helper.startSequence();
		for (int i = 0; i < files.length; i++) {
			String file = files[i];
			int at = i * 50;
			sequence = sequence.thenExecute(() -> {
				BlockPos pos = standAt(player, helper, at);
				level.getChunk(pos);
				level.setBlock(pos, Blocks.GOLD_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
				Paster.paste(player, file, Rotation.NONE, false);
			}).thenWaitUntil(() -> helper.assertFalse(Paster.busy(), "pasting " + file)).thenExecute(() -> {
				BlockPos pos = standAt(player, helper, at);
				check(level.getBlockState(pos).is(Blocks.STONE), file + " stone");
				check(level.getBlockState(pos.east()).is(Blocks.SHORT_GRASS), file + " old grass: " + level.getBlockState(pos.east()));
				BlockState stairs = level.getBlockState(pos.east(2));
				check(stairs.is(Blocks.OAK_STAIRS) && stairs.getValue(StairBlock.FACING) == Direction.EAST, file + " stairs: " + stairs);
				check(level.getBlockEntity(pos.east(3)) instanceof ChestBlockEntity chest && chest.getItem(0).is(Items.DIAMOND)
						&& chest.getItem(0).getCount() == 5, file + " chest contents");
				check(level.isEmptyBlock(pos.east(4)), file + " command block left out");
				Paster.undo(player);
			}).thenWaitUntil(() -> helper.assertFalse(Paster.busy(), "undoing " + file)).thenExecute(() -> {
				BlockPos pos = standAt(player, helper, at);
				check(level.getBlockState(pos).is(Blocks.GOLD_BLOCK), file + " undo brings back the old block");
				check(level.isEmptyBlock(pos.east(3)), file + " undo removes the chest");
			});
		}

		// Wait, so the two lag measurements don't disturb each other.
		sequence.thenWaitUntil(() -> helper.assertTrue(OrbitalTest.done, "orbital test first")).thenExecute(() -> {
			standAt(player, helper, 250);
			Paster.paste(player, "test.nbt", Rotation.CLOCKWISE_90, false);
		}).thenWaitUntil(() -> helper.assertFalse(Paster.busy(), "pasting rotated")).thenExecute(() -> {
			BlockPos pos = standAt(player, helper, 250);
			check(level.getBlockState(pos).is(Blocks.STONE), "rotated stone");
			BlockState stairs = level.getBlockState(pos.south(2));
			check(stairs.is(Blocks.OAK_STAIRS) && stairs.getValue(StairBlock.FACING) == Direction.SOUTH, "rotated stairs: " + stairs);
			// Nothing here is loaded yet, so this also covers waiting for chunks.
			standAt(player, helper, 2000);
			worst = 0;
			start = System.nanoTime();
			Paster.paste(player, "big.schem", Rotation.NONE, false);
		}).thenWaitUntil(() -> helper.assertFalse(Paster.busy(), "pasting big")).thenExecute(() -> {
			BlockPos pos = standAt(player, helper, 2000);
			System.out.printf("LAG paste 655360 blocks: slowest tick %.0f ms%n", worst);
			check(level.getBlockState(pos).is(Blocks.GLASS) && !level.isEmptyBlock(pos.offset(127, 39, 127)), "big paste");
			worst = 0;
			Paster.undo(player);
		}).thenWaitUntil(() -> helper.assertFalse(Paster.busy(), "undoing big")).thenExecute(() -> {
			System.out.printf("LAG undo 655360 blocks: slowest tick %.0f ms%n", worst);
			BlockPos pos = standAt(player, helper, 2000);
			check(level.isEmptyBlock(pos) && level.isEmptyBlock(pos.offset(127, 39, 127)), "big undo");
		}).thenExecute(() -> OrbitalTest.finished++).thenSucceed();
	}
}
