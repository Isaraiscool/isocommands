package dev.isocommands.mixin;

import dev.isocommands.Core;
import net.minecraft.world.entity.player.Inventory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Inventory.class)
abstract class InventoryMixin {
	/** Only runs when a death really drops items, so totems and keepInventory are left alone. */
	@Inject(method = "dropAll", at = @At("HEAD"))
	private void isocommands$normalizeDrops(CallbackInfo info) {
		Core.part().droppingAll((Inventory) (Object) this);
	}
}
