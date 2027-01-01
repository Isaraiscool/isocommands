package dev.isocommands.live;

import java.util.Set;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

public record Location(String dimension, double x, double y, double z, float yaw, float pitch) {
	public static Location of(ServerPlayer player) {
		return new Location(player.level().dimension().identifier().toString(),
				player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
	}

	/** Returns false if the dimension no longer exists. */
	public boolean send(ServerPlayer player) {
		Identifier id = dimension == null ? null : Identifier.tryParse(dimension);
		if (id == null) return false;
		ServerLevel level = player.level().getServer().getLevel(ResourceKey.create(Registries.DIMENSION, id));
		return level != null && player.teleportTo(level, x, y, z, Set.of(), yaw, pitch, true);
	}
}
