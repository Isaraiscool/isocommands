package dev.isocommands.live;

import dev.isocommands.mixin.MobAccessor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.skeleton.WitherSkeleton;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Instrument;
import net.minecraft.world.item.InstrumentItem;
import net.minecraft.world.item.Instruments;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.equipment.trim.ArmorTrim;
import net.minecraft.world.item.equipment.trim.TrimMaterial;
import net.minecraft.world.item.equipment.trim.TrimMaterials;
import net.minecraft.world.item.equipment.trim.TrimPatterns;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BannerPatterns;
import net.minecraft.world.phys.Vec3;

/** A one-use horn that sends 20 soldiers after whoever is closest to the player's crosshair. */
public final class Nulls {
	private static final String TAG = "iso_nulls";
	private static final int COUNT = 20;
	private static final int MAX = 60;
	private static final int LIFE = 60 * 20;
	/** How long they hold the fishing rod before pulling it. */
	private static final int LEAVE = 20;
	private static final double RANGE = 64;
	private static final double AIM = Math.cos(Math.toRadians(20));

	private record Soldier(LivingEntity target, int until, boolean leaving) {}

	/** One blown horn, until all of its soldiers have dropped in. */
	private static final class Wave {
		final ServerLevel level;
		final Vec3 centre;
		final float yaw;
		final LivingEntity target;
		final int until;
		int next;
		int count;

		Wave(ServerPlayer owner, LivingEntity target) {
			level = owner.level();
			centre = owner.position();
			yaw = owner.getYRot();
			this.target = target;
			next = level.getServer().getTickCount();
			until = next + LIFE;
		}
	}

	private static final List<Wave> WAVES = new ArrayList<>();
	private static final Map<Mob, Soldier> ACTIVE = new HashMap<>();
	/** Left over from a crash or an unloaded chunk. Removed at the end of the tick. */
	private static final List<Entity> STRAY = new ArrayList<>();

	static ItemStack horn(RegistryAccess registries) {
		Holder<Instrument> sound = registries.lookupOrThrow(Registries.INSTRUMENT).getOrThrow(Instruments.CALL_GOAT_HORN);
		ItemStack horn = InstrumentItem.create(Items.GOAT_HORN, sound);
		CompoundTag tag = new CompoundTag();
		tag.putBoolean(TAG, true);
		horn.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
		BoostedItems.markSpecial(horn);
		horn.set(DataComponents.CUSTOM_NAME, Component.literal("Null Horn"));
		horn.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		return horn;
	}

	/** Returns false if this is an ordinary item, so it should behave normally. */
	static boolean use(ServerPlayer player, ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (!Live.config.allowNulls || !stack.is(Items.GOAT_HORN) || data == null || !data.copyTag().contains(TAG)) return false;
		String reply;
		LivingEntity target = aimedAt(player);
		if (player.level().getDifficulty() == Difficulty.PEACEFUL) {
			reply = "Nulls can't exist on peaceful";
		} else if (ACTIVE.size() + WAVES.stream().mapToInt(wave -> COUNT - wave.count).sum() + COUNT > MAX) {
			reply = "Too many Nulls already";
		} else if (target == null) {
			reply = "Look at someone first";
		} else {
			Holder<Instrument> sound = player.registryAccess().lookupOrThrow(Registries.INSTRUMENT).getOrThrow(Instruments.CALL_GOAT_HORN);
			player.level().playSound(player, player.getX(), player.getY(), player.getZ(), sound.value().soundEvent(), SoundSource.RECORDS, 4, 1);
			player.onEquippedItemBroken(stack, stack == player.getMainHandItem() ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND);
			stack.shrink(1);
			WAVES.add(new Wave(player, target));
			reply = "The Nulls are after " + target.getName().getString();
		}
		player.containerMenu.sendAllDataToRemote();
		player.sendSystemMessage(Component.literal(reply), true);
		return true;
	}

	/** Players first. A mob only counts if no player is near the crosshair. */
	private static LivingEntity aimedAt(ServerPlayer player) {
		Vec3 look = player.getLookAngle();
		List<LivingEntity> seen = player.level().getEntitiesOfClass(LivingEntity.class, player.getBoundingBox().inflate(RANGE), entity ->
				mayAttack(player, entity) && closeness(player, look, entity) > AIM && player.hasLineOfSight(entity));
		return seen.stream().max(Comparator.<LivingEntity, Boolean>comparing(entity -> entity instanceof ServerPlayer)
				.thenComparing(entity -> closeness(player, look, entity))).orElse(null);
	}

	/** 1 is exactly on the crosshair. */
	private static double closeness(ServerPlayer player, Vec3 look, LivingEntity entity) {
		return entity.getBoundingBox().getCenter().subtract(player.getEyePosition()).normalize().dot(look);
	}

	private static boolean mayAttack(ServerPlayer owner, LivingEntity entity) {
		if (entity == owner || !entity.isAlive() || ACTIVE.containsKey(entity)) return false;
		if (entity instanceof ServerPlayer other) return !other.getAbilities().invulnerable && !Live.isAllowed(other);
		return entity instanceof Mob;
	}

	/** 1 to 4 drop in every second. */
	private static void tickWaves(int now) {
		WAVES.removeIf(wave -> {
			if (gone(wave.target, wave.level)) return true;
			if (now < wave.next) return false;
			wave.next = now + 20;
			int group = 1 + wave.level.getRandom().nextInt(4);
			while (group-- > 0 && wave.count < COUNT) drop(wave, wave.count++);
			return wave.count >= COUNT;
		});
	}

	private static boolean gone(LivingEntity target, net.minecraft.world.level.Level level) {
		return !target.isAlive() || target.isRemoved() || target.level() != level;
	}

	private static void drop(Wave wave, int i) {
		ServerLevel level = wave.level;
		WitherSkeleton mob = EntityTypes.WITHER_SKELETON.create(level, EntitySpawnReason.MOB_SUMMONED);
		if (mob == null) return;
		double angle = level.getRandom().nextDouble() * 2 * Math.PI;
		double radius = 2.5 + level.getRandom().nextDouble() * 3;
		Vec3 spot = ground(level, mob, wave.centre, Math.cos(angle) * radius, Math.sin(angle) * radius);
		mob.snapTo(above(level, mob, spot, 3 + level.getRandom().nextInt(3)), wave.yaw, 0);
		dress(mob, i == 0 ? TrimMaterials.REDSTONE : i <= 2 ? TrimMaterials.QUARTZ : TrimMaterials.NETHERITE, level.registryAccess());
		mob.addTag(TAG);
		mob.setSilent(true);
		mob.setInvisible(true);
		// Also as an effect, because the game recalculates plain invisibility after eating.
		mob.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, MobEffectInstance.INFINITE_DURATION, 0, false, false));
		mob.setPersistenceRequired();
		mob.setCanPickUpLoot(false);
		mob.setCustomName(Component.literal(mob.getStringUUID().substring(0, 8)));
		mob.setCustomNameVisible(true);
		mob.getAttribute(Attributes.SCALE).setBaseValue(0.8); // the height of a player
		mob.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.3);
		mob.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(RANGE + 16);
		mob.getAttribute(Attributes.SAFE_FALL_DISTANCE).setBaseValue(10);
		((MobAccessor) mob).getTargetSelector().removeAllGoals(goal -> true);
		mob.removeAllGoals(goal -> true);
		((MobAccessor) mob).getGoalSelector().addGoal(0, new PvpGoal(mob, wave.target));
		mob.setTarget(wave.target);
		ACTIVE.put(mob, new Soldier(wave.target, wave.until, false));
		level.addFreshEntity(mob);
		level.sendParticles(ParticleTypes.LARGE_SMOKE, mob.getX(), mob.getY() + 1, mob.getZ(), 12, 0.3, 0.6, 0.3, 0.02);
	}

	/** Lower if there is a ceiling. */
	private static Vec3 above(ServerLevel level, Mob mob, Vec3 spot, int height) {
		for (int up = 1; up <= height; up++) {
			if (!level.noCollision(mob.getType().getDimensions().makeBoundingBox(spot.add(0, up, 0)))) return spot.add(0, up - 1, 0);
		}
		return spot.add(0, height, 0);
	}

	/** The nearest free spot up or down from the owner's feet, or the owner's own spot. */
	private static Vec3 ground(ServerLevel level, Mob mob, Vec3 centre, double dx, double dz) {
		for (int step = 0; step <= 8; step++) {
			int dy = step % 2 == 0 ? step / 2 : -(step + 1) / 2;
			Vec3 spot = new Vec3(centre.x + dx, Math.floor(centre.y) + dy, centre.z + dz);
			if (level.noCollision(mob.getType().getDimensions().makeBoundingBox(spot)) && !level.isEmptyBlock(BlockPos.containing(spot).below())) return spot;
		}
		return centre;
	}

	private static void dress(Mob mob, ResourceKey<TrimMaterial> rank, RegistryAccess registries) {
		mob.setItemSlot(EquipmentSlot.HEAD, armor(Items.NETHERITE_HELMET, TrimMaterials.NETHERITE, registries));
		mob.setItemSlot(EquipmentSlot.CHEST, armor(Items.NETHERITE_CHESTPLATE, rank, registries));
		mob.setItemSlot(EquipmentSlot.LEGS, armor(Items.NETHERITE_LEGGINGS, TrimMaterials.NETHERITE, registries));
		mob.setItemSlot(EquipmentSlot.FEET, armor(Items.NETHERITE_BOOTS, TrimMaterials.NETHERITE, registries));
		mob.setItemSlot(EquipmentSlot.MAINHAND, shiny(Items.NETHERITE_SWORD));
		mob.setItemSlot(EquipmentSlot.OFFHAND, shield(registries));
		for (EquipmentSlot slot : EquipmentSlot.values()) mob.setDropChance(slot, 0);
	}

	/** Only looks enchanted. */
	static ItemStack shiny(Item item) {
		ItemStack stack = new ItemStack(item);
		stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		return stack;
	}

	private static ItemStack armor(Item item, ResourceKey<TrimMaterial> material, RegistryAccess registries) {
		ItemStack stack = shiny(item);
		stack.set(DataComponents.TRIM, new ArmorTrim(registries.lookupOrThrow(Registries.TRIM_MATERIAL).getOrThrow(material),
				registries.lookupOrThrow(Registries.TRIM_PATTERN).getOrThrow(TrimPatterns.FLOW)));
		return stack;
	}

	private static ItemStack shield(RegistryAccess registries) {
		HolderLookup.RegistryLookup<net.minecraft.world.level.block.entity.BannerPattern> patterns = registries.lookupOrThrow(Registries.BANNER_PATTERN);
		ItemStack shield = shiny(Items.SHIELD);
		shield.set(DataComponents.BASE_COLOR, DyeColor.LIGHT_GRAY);
		shield.set(DataComponents.BANNER_PATTERNS, new BannerPatternLayers.Builder()
				.add(patterns.getOrThrow(BannerPatterns.BRICKS), DyeColor.BLACK)
				.add(patterns.getOrThrow(BannerPatterns.GRADIENT), DyeColor.BLACK)
				.add(patterns.getOrThrow(BannerPatterns.CURLY_BORDER), DyeColor.BLACK)
				.add(patterns.getOrThrow(BannerPatterns.CIRCLE_MIDDLE), DyeColor.WHITE).build());
		return shield;
	}

	static void tick(MinecraftServer server) {
		STRAY.forEach(Entity::discard);
		STRAY.clear();
		int now = server.getTickCount();
		tickWaves(now);
		if (ACTIVE.isEmpty()) return;
		ACTIVE.entrySet().removeIf(entry -> {
			Mob mob = entry.getKey();
			LivingEntity target = entry.getValue().target;
			if (mob.isRemoved()) return true;
			if (entry.getValue().leaving) {
				mob.removeAllGoals(goal -> true);
				if (now < entry.getValue().until) return false;
				mob.swingForAttack(InteractionHand.MAIN_HAND);
				sound(mob, SoundEvents.FISHING_BOBBER_RETRIEVE);
				breakRod(mob);
				vanish(mob);
				return true;
			}
			if (now >= entry.getValue().until || gone(target, mob.level())) {
				castRod(mob);
				entry.setValue(new Soldier(target, now + LEAVE, true));
				return false;
			}
			// Changing what it holds gives a skeleton its normal attack back, so keep taking that away.
			mob.removeAllGoals(goal -> !(goal instanceof PvpGoal));
			return false;
		});
	}

	/** The fight is over: they take out a fishing rod, and pulling it makes them disappear. */
	private static void castRod(Mob mob) {
		mob.removeAllGoals(goal -> true);
		mob.stopUsingItem();
		mob.getNavigation().stop();
		mob.setSprinting(false);
		mob.setItemSlot(EquipmentSlot.MAINHAND, shiny(Items.FISHING_ROD));
		mob.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
		mob.swingForAttack(InteractionHand.MAIN_HAND);
		sound(mob, SoundEvents.FISHING_BOBBER_THROW);
	}

	private static void breakRod(Mob mob) {
		sound(mob, SoundEvents.ITEM_BREAK.value());
		((ServerLevel) mob.level()).sendParticles(new ItemParticleOption(ParticleTypes.ITEM, Items.FISHING_ROD),
				mob.getX(), mob.getY() + 1.2, mob.getZ(), 8, 0.2, 0.2, 0.2, 0.05);
		mob.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
	}

	private static void sound(Mob mob, SoundEvent sound) {
		mob.level().playSound(null, mob.getX(), mob.getY(), mob.getZ(), sound, SoundSource.HOSTILE, 0.3F, 1);
	}

	private static void vanish(Mob mob) {
		((ServerLevel) mob.level()).sendParticles(ParticleTypes.LARGE_SMOKE, mob.getX(), mob.getY() + 1, mob.getZ(), 12, 0.3, 0.6, 0.3, 0.02);
		mob.discard();
	}

	static void loaded(Entity entity) {
		if (entity.entityTags().contains(TAG) && !ACTIVE.containsKey(entity)) STRAY.add(entity);
	}

	/** Nulls only ever hurt the one they were sent after. */
	static boolean allowDamage(LivingEntity victim, Entity attacker) {
		if (attacker == null || !attacker.entityTags().contains(TAG)) return true;
		Soldier soldier = ACTIVE.get(attacker);
		return soldier != null && soldier.target == victim;
	}

	/** They vanish instead of dying, so there is nothing to collect. */
	static boolean allowDeath(LivingEntity entity) {
		if (!entity.entityTags().contains(TAG)) return true;
		vanish((Mob) entity);
		return false;
	}

	public static List<Mob> active() {
		return List.copyOf(ACTIVE.keySet());
	}

	public static LivingEntity target(Mob soldier) {
		return ACTIVE.get(soldier).target;
	}

	static boolean busy() {
		return !ACTIVE.isEmpty() || !WAVES.isEmpty();
	}

	static void clear() {
		ACTIVE.keySet().forEach(Entity::discard);
		ACTIVE.clear();
		WAVES.clear();
		STRAY.clear();
	}
}
