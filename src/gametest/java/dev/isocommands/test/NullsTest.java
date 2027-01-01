package dev.isocommands.test;

import dev.isocommands.live.Config;
import dev.isocommands.live.Live;
import dev.isocommands.live.Nulls;
import java.util.HashSet;
import java.util.Set;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Blows the horn at a real player object and lets the Nulls fight it. */
public class NullsTest {
	private static final Set<String> SEEN = new HashSet<>();
	private static float lowest;
	private static Mob eater;
	private static int before = 4;
	private static final java.util.Map<Mob, Vec3> POSITIONS = new java.util.HashMap<>();
	private static double travelled;
	private static int ticks;
	private static int air;

	private static void check(boolean ok, String what) {
		if (!ok) throw new IllegalStateException("FAILED: " + what);
	}

	private static void command(ServerPlayer player, String command) {
		try {
			player.level().getServer().getCommands().getDispatcher().execute(command, player.createCommandSourceStack());
		} catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
			throw new IllegalStateException(e);
		}
	}

	private static ItemStack horn(ServerPlayer player) {
		player.getInventory().clearContent();
		command(player, "i nulls");
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			ItemStack stack = player.getInventory().getItem(slot);
			if (!stack.is(Items.GOAT_HORN)) continue;
			player.getInventory().setItem(slot, ItemStack.EMPTY);
			return stack;
		}
		throw new IllegalStateException("FAILED: no horn");
	}

	private static void blow(ServerPlayer player, ItemStack horn) {
		player.setItemInHand(InteractionHand.MAIN_HAND, horn);
		UseItemCallback.EVENT.invoker().interact(player, player.level(), InteractionHand.MAIN_HAND);
	}

	private static void place(ServerPlayer player, Vec3 spot, Vec3 lookAt) {
		player.setPos(spot);
		if (lookAt != null) player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, lookAt);
	}

	@GameTest(maxTicks = 12000)
	public void nulls(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerPlayer owner = helper.makeMockServerPlayerInLevel();
		ServerPlayer friend = helper.makeMockServerPlayerInLevel();
		ServerPlayer enemy = helper.makeMockServerPlayerInLevel();
		for (ServerPlayer player : new ServerPlayer[] {owner, friend, enemy}) player.setGameMode(GameType.SURVIVAL);
		BlockPos floor = new BlockPos(helper.absolutePos(BlockPos.ZERO).getX(), 40, helper.absolutePos(BlockPos.ZERO).getZ() - 400);
		Vec3 centre = new Vec3(floor.getX() + 0.5, 41, floor.getZ() + 0.5);
		Vec3 enemySpot = centre.add(0, 0, 24);
		AABB arena = new AABB(floor).inflate(70);

		helper.startSequence().thenWaitUntil(() -> helper.assertTrue(OrbitalTest.finished == 3, "other tests first"))
				.thenWaitUntil(() -> helper.assertTrue(owner.connection.hasClientLoaded() && enemy.connection.hasClientLoaded(), "players loaded"))
				.thenExecute(() -> {
					level.getServer().setDifficulty(Difficulty.NORMAL, true);
					for (int x = -32; x <= 32; x += 16) for (int z = -32; z <= 64; z += 16) level.setChunkForced((floor.getX() + x) >> 4, (floor.getZ() + z) >> 4, true);
					for (BlockPos pos : BlockPos.betweenClosed(floor.offset(-28, 0, -28), floor.offset(28, 0, 52))) level.setBlock(pos, Blocks.STONE.defaultBlockState(), 2);
					Live.config = new Config();
					Live.config.allowOfflineMode = true;
					Live.config.requireClientMod = false;
					Live.config.uuid = owner.getUUID().toString();
					Config.Friend listed = new Config.Friend();
					listed.name = "friend";
					listed.uuid = friend.getUUID().toString();
					Live.config.whitelist.add(listed);
					place(owner, centre, enemySpot.add(0, 1, 0));
					// The friend is closer to the crosshair than the enemy.
					place(friend, centre.add(0, 0, 7), null);
					place(enemy, enemySpot.add(2, 0, 0), null);
				}).thenIdle(40).thenExecute(() -> {
					place(owner, centre, centre.add(0, 1, -20));
					ItemStack horn = horn(owner);
					blow(owner, horn);
					check(Nulls.active().isEmpty() && !owner.getMainHandItem().isEmpty(), "nobody in sight keeps the horn");
					place(owner, centre, enemySpot.add(0, 1, 0));
					blow(owner, horn);
					check(owner.getMainHandItem().isEmpty(), "the horn is used up");
					enemy.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(1000);
					enemy.setHealth(1000);
				}).thenIdle(2).thenExecute(() -> {
					int first = Nulls.active().size();
					check(first >= 1 && first <= 4, "1 to 4 at first, got " + first);
					for (Mob mob : Nulls.active()) check(mob.getY() > 43 && !mob.onGround(), "they drop from the sky, at " + mob.getY());
				}).thenExecuteFor(420, () -> {
					enemy.setPos(enemySpot.add(2, 0, 0));
					int count = Nulls.active().size();
					check(count - before <= 4, "at most 4 at a time");
					for (Mob mob : Nulls.active()) {
						Vec3 last = POSITIONS.put(mob, mob.position());
						if (last == null || !mob.isSprinting() || mob.distanceTo(enemy) < 7.5 || mob.tickCount < 30) continue;
						travelled += mob.position().subtract(last).horizontalDistance();
						ticks++;
						if (!mob.onGround()) air++;
					}
					before = count;
				}).thenExecute(() -> {
					check(Nulls.active().size() == 20, "20 Nulls, got " + Nulls.active().size());
					double speed = travelled / ticks * 20;
					System.out.printf("NULLS chase at %.1f blocks/s, in the air %d%% of %d ticks%n", speed, 100 * air / ticks, ticks);
					check(speed > 5.5 && speed < 7.5, "as fast as a sprint jumping player, " + speed);
					check(air * 2 > ticks, "they sprint jump");
					for (Mob mob : Nulls.active()) check(mob.getHealth() == mob.getMaxHealth(), "the fall doesn't hurt them");
					for (Mob mob : Nulls.active()) check(Nulls.target(mob) == enemy, "after the enemy, not " + Nulls.target(mob));
					enemy.setHealth(1000);
					lowest = 1000;
					OrbitalTest.worst = 0;
				}).thenExecuteFor(300, () -> {
					// Mock players have no client, so hold it in place.
					enemy.setPos(enemySpot.add(2, 0, 0));
					lowest = Math.min(lowest, enemy.getHealth());
					for (Mob mob : Nulls.active()) {
						if (mob.isBlocking()) SEEN.add("blocks");
						if (!mob.onGround()) SEEN.add("jumps");
						if (mob.isSprinting()) SEEN.add("sprints");
						if (!mob.isInvisible()) SEEN.add("VISIBLE");
						if (mob.isUsingItem() && mob.getMainHandItem().is(Items.GOLDEN_APPLE)) SEEN.add("eats");
						for (var slot : net.minecraft.world.entity.EquipmentSlot.values()) {
							if (!mob.getItemBySlot(slot).isEmpty() && !mob.getItemBySlot(slot).hasFoil()) SEEN.add("NOT SHINY " + slot);
						}
					}
					if (eater == null && lowest < 900) {
						eater = Nulls.active().getFirst();
						eater.setHealth(4);
					}
				}).thenExecute(() -> {
					System.out.printf("LAG 20 Nulls fighting: slowest tick %.0f ms%n", OrbitalTest.worst);
					System.out.println("NULLS did " + (1000 - lowest) + " damage in 15 s, seen " + SEEN);
					check(lowest < 900, "they hurt the enemy");
					check(SEEN.size() == 4, "they fight like players, seen " + SEEN);
					check(eater.getHealth() > 4 && eater.getMainHandItem().is(Items.NETHERITE_SWORD), "eating heals and the sword comes back, " + eater.getHealth() + " " + eater.getMainHandItem());
					check(owner.getHealth() == owner.getMaxHealth() && friend.getHealth() == friend.getMaxHealth(), "owner and friend unhurt");
					Mob victim = Nulls.active().getFirst();
					check(Nulls.active().stream().map(mob -> mob.getCustomName().getString()).distinct().count() == 20, "20 different names");
					System.out.println("NULLS names " + Nulls.active().stream().limit(4).map(mob -> mob.getCustomName().getString()).toList());
					victim.hurtServer(level, level.damageSources().generic(), 1000); // a shield would block a hit
					check(victim.isRemoved(), "a beaten Null vanishes");
				}).thenIdle(5).thenExecute(() -> {
					check(Nulls.active().size() == 19, "one less");
					enemy.setHealth(1);
				}).thenWaitUntil(() -> helper.assertTrue(!enemy.isAlive(), "the enemy is still alive")).thenIdle(5).thenExecute(() -> {
					check(Nulls.active().size() == 19, "they are still there");
					for (Mob mob : Nulls.active()) check(mob.getMainHandItem().is(Items.FISHING_ROD), "they take out a fishing rod");
				}).thenIdle(30).thenExecute(() -> {
					check(!enemy.isAlive(), "the enemy dies");
					check(Nulls.active().isEmpty(), "pulling the rod makes them vanish");
					check(level.getEntitiesOfClass(Mob.class, arena, mob -> mob.entityTags().contains("iso_nulls")).isEmpty(), "none left behind");
					for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, arena)) {
						check(!item.getItem().is(Items.NETHERITE_SWORD) && !item.getItem().is(Items.SHIELD) && !item.getItem().is(Items.NETHERITE_CHESTPLATE), "no drops");
					}
					ItemStack horn = horn(owner);
					Live.config.uuid = "";
					blow(owner, horn);
					check(Nulls.active().isEmpty() && !horn.isEmpty(), "for anyone else it is a normal horn");
					for (ServerPlayer player : new ServerPlayer[] {owner, friend, enemy}) level.getServer().getPlayerList().remove(player);
				}).thenExecute(() -> OrbitalTest.finished++).thenSucceed();
	}
}
