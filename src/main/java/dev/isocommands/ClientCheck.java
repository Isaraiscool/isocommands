package dev.isocommands;

import net.fabricmc.fabric.api.networking.v1.ClientboundPlayChannelEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;

/**
 * Tells whether a player has this mod in their own game. When joining, a Fabric client lists the messages it
 * understands, so it's enough for the client to understand this one. It is never sent.
 */
public final class ClientCheck {
	record Hello() implements CustomPacketPayload {
		static final Type<Hello> TYPE = new Type<>(Identifier.fromNamespaceAndPath("isocommands", "hello"));

		@Override
		public Type<Hello> type() {
			return TYPE;
		}
	}

	private ClientCheck() {}

	static void register() {
		PayloadTypeRegistry.clientboundPlay().register(Hello.TYPE, StreamCodec.unit(new Hello()));
		// The list arrives a moment after joining.
		ClientboundPlayChannelEvents.REGISTER.register((listener, sender, server, channels) -> {
			if (channels.contains(Hello.TYPE.id())) server.execute(() -> Core.part().clientModFound(listener.getPlayer()));
		});
	}

	public static boolean has(ServerPlayer player) {
		return player.connection != null && ServerPlayNetworking.canSend(player, Hello.TYPE);
	}
}
