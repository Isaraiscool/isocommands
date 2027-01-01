package dev.isocommands.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.isocommands.Core;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
	@WrapMethod(method = "checkTotemDeathProtection")
	private boolean isocommands$stasisTotem(DamageSource source, Operation<Boolean> original) {
		// Checked first, because the totem is gone once it has popped.
		boolean linked = (Object) this instanceof ServerPlayer player && Core.part().holdsLinkedTotem(player);
		boolean saved = original.call(source);
		if (saved && linked) Core.part().totemPopped((ServerPlayer) (Object) this);
		return saved;
	}
}
