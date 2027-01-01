package dev.isocommands;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/** Only runs in a player's own game. */
public final class ClientMod implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ClientPlayNetworking.registerGlobalReceiver(ClientCheck.Hello.TYPE, (payload, context) -> {});
	}
}
