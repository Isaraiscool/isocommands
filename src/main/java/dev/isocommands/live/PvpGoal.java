package dev.isocommands.live;

import java.util.EnumSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** Fights one target the way a player would: sprint jumps in, circles, jumps for critical hits, blocks between hits and eats when low. */
final class PvpGoal extends Goal {
	private static final double REACH = 3;
	private static final int SWORD_COOLDOWN = 13;
	private static final double DAMAGE = 1; // plus the sword, like a player
	private static final double CRITICAL = 5; // makes 8 into 12, the normal 1.5 times

	private static final double SPRINT_JUMP = 0.355; // blocks per tick

	private final PathfinderMob mob;
	private final LivingEntity target;
	private int cooldown;
	private int side = 1;
	private int sideTicks;
	private int pathTicks;
	private int apples = 1;
	private ItemStack sword = ItemStack.EMPTY;

	PvpGoal(PathfinderMob mob, LivingEntity target) {
		this.mob = mob;
		this.target = target;
		pathTicks = mob.getRandom().nextInt(10); // not all 20 in the same tick
		mob.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(DAMAGE);
		setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
	}

	@Override
	public boolean canUse() {
		return target.isAlive();
	}

	@Override
	public boolean requiresUpdateEveryTick() {
		return true;
	}

	@Override
	public void tick() {
		if (cooldown > 0) cooldown--;
		mob.getLookControl().setLookAt(target, 60, 60);
		double distance = Math.sqrt(mob.distanceToSqr(target));
		if (eating(distance)) return;

		boolean sees = mob.getSensing().hasLineOfSight(target);
		if (distance > 4.5 || !sees) {
			lowerShield();
			mob.setSprinting(true);
			if (--pathTicks <= 0) {
				pathTicks = 8 + mob.getRandom().nextInt(5);
				mob.getNavigation().moveTo(target, 1);
			}
			// Jumping while sprinting gives the same push forward a player gets.
			if (sees && distance > 7 && mob.onGround() && !mob.getNavigation().isDone()) mob.getJumpControl().jump();
			if (sees && distance > 5 && !mob.onGround() && !mob.horizontalCollision) fly();
			return;
		}

		mob.setSprinting(false);
		mob.getNavigation().stop();
		circle(distance);
		if (cooldown == 4 && mob.onGround() && mob.getRandom().nextInt(3) > 0) mob.getJumpControl().jump();
		boolean falling = !mob.onGround() && mob.getDeltaMovement().y < 0;
		boolean rising = !mob.onGround() && !falling;
		if (cooldown == 0 && !rising && distance <= REACH) {
			hit(falling);
		} else if (cooldown > 5 && !mob.isUsingItem() && mob.getRandom().nextInt(4) == 0) {
			mob.startUsingItem(InteractionHand.OFF_HAND);
		} else if (cooldown <= 2) {
			lowerShield();
		}
	}

	/** Mobs barely move forward in the air, so give it the speed of a sprint jumping player. */
	private void fly() {
		Vec3 line = target.position().subtract(mob.position()).horizontal().normalize().scale(SPRINT_JUMP);
		mob.setDeltaMovement(line.x, mob.getDeltaMovement().y, line.z);
	}

	/** Keeps just inside its own reach and changes direction at random, so it's hard to hit. */
	private void circle(double distance) {
		if (--sideTicks <= 0) {
			sideTicks = 12 + mob.getRandom().nextInt(25);
			side = mob.getRandom().nextBoolean() ? 1 : -1;
		}
		float forward = distance > 2.6 ? 0.8F : distance < 1.8 ? -0.5F : 0.1F;
		mob.getMoveControl().strafe(forward, 0.6F * side);
	}

	private void hit(boolean critical) {
		lowerShield();
		cooldown = SWORD_COOLDOWN + mob.getRandom().nextInt(4);
		ServerLevel level = (ServerLevel) mob.level();
		boolean withered = target.hasEffect(MobEffects.WITHER);
		var damage = mob.getAttribute(Attributes.ATTACK_DAMAGE);
		damage.setBaseValue(critical ? CRITICAL : DAMAGE);
		mob.swingForAttack(InteractionHand.MAIN_HAND);
		if (mob.doHurtTarget(level, target) && critical) {
			level.getChunkSource().sendToTrackingPlayersAndSelf(target,
					new net.minecraft.network.protocol.game.ClientboundAnimatePacket(target, net.minecraft.network.protocol.game.ClientboundAnimatePacket.CRITICAL_HIT));
		}
		damage.setBaseValue(DAMAGE);
		if (!withered) target.removeEffect(MobEffects.WITHER); // the body is a wither skeleton, a Null is not
	}

	/** One golden apple each. Backs away while eating it. */
	private boolean eating(double distance) {
		if (!sword.isEmpty()) {
			if (mob.isUsingItem()) {
				if (distance < 8) mob.getMoveControl().strafe(-1, 0.4F * side);
				return true;
			}
			// Undead bodies ignore the apple's own effect.
			if (!mob.getMainHandItem().is(Items.GOLDEN_APPLE)) mob.heal(10);
			mob.setItemSlot(EquipmentSlot.MAINHAND, sword);
			sword = ItemStack.EMPTY;
		} else if (apples > 0 && mob.getHealth() < 9) {
			apples--;
			lowerShield();
			mob.getNavigation().stop();
			sword = mob.getMainHandItem().copy();
			mob.setItemSlot(EquipmentSlot.MAINHAND, Nulls.shiny(Items.GOLDEN_APPLE));
			mob.startUsingItem(InteractionHand.MAIN_HAND);
			return true;
		}
		return false;
	}

	private void lowerShield() {
		if (mob.isUsingItem()) mob.stopUsingItem();
	}
}
