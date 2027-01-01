package dev.isocommands;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;

/** Lets the server ask a player's game for the schematics on their own computer. ClientMod answers. */
public final class ClientFiles {
	/** More than this could take so long to send that the player times out. */
	static final int MAX_BYTES = 8 << 20;
	static final int MAX_NAMES = 1000;
	private static final int MAX_NAME = 256;

	/** An empty name asks for the list. */
	record Want(int id, String name) implements CustomPacketPayload {
		static final Type<Want> TYPE = new Type<>(Identifier.fromNamespaceAndPath("isocommands", "want"));
		static final StreamCodec<FriendlyByteBuf, Want> CODEC = StreamCodec.composite(
				ByteBufCodecs.VAR_INT, Want::id, ByteBufCodecs.stringUtf8(MAX_NAME), Want::name, Want::new);

		@Override
		public Type<Want> type() {
			return TYPE;
		}
	}

	/** problem is empty when it worked. */
	record Answer(int id, String problem, List<String> names, byte[] file) implements CustomPacketPayload {
		static final Type<Answer> TYPE = new Type<>(Identifier.fromNamespaceAndPath("isocommands", "answer"));
		static final StreamCodec<FriendlyByteBuf, Answer> CODEC = StreamCodec.composite(
				ByteBufCodecs.VAR_INT, Answer::id, ByteBufCodecs.stringUtf8(MAX_NAME), Answer::problem,
				ByteBufCodecs.stringUtf8(MAX_NAME).apply(ByteBufCodecs.list(MAX_NAMES)), Answer::names,
				ByteBufCodecs.byteArray(MAX_BYTES), Answer::file, Answer::new);

		@Override
		public Type<Answer> type() {
			return TYPE;
		}
	}

	private record Waiting(UUID player, CompletableFuture<Answer> answer) {}

	private static final Map<Integer, Waiting> WAITING = new ConcurrentHashMap<>();
	private static final AtomicInteger NEXT = new AtomicInteger();

	private ClientFiles() {}

	static void register() {
		PayloadTypeRegistry.clientboundPlay().register(Want.TYPE, Want.CODEC);
		PayloadTypeRegistry.serverboundPlay().registerLarge(Answer.TYPE, Answer.CODEC, MAX_BYTES + (1 << 20));
	}

	/** False for someone without this mod in their own game. */
	public static boolean canAsk(ServerPlayer player) {
		return player.connection != null && ServerPlayNetworking.canSend(player, Want.TYPE);
	}

	public static CompletableFuture<List<String>> list(ServerPlayer player) {
		return ask(player, "", 2).thenApply(Answer::names).exceptionally(error -> List.of());
	}

	/** Fails with a readable message if the player's game can't send it. Empty if they have no such file. */
	public static CompletableFuture<byte[]> read(ServerPlayer player, String name) {
		return ask(player, name, 60).thenApply(answer -> {
			if (!answer.problem.isEmpty()) throw new IllegalStateException(answer.problem);
			return answer.file;
		});
	}

	private static CompletableFuture<Answer> ask(ServerPlayer player, String name, int seconds) {
		// Only listens to players it has asked, so nobody else's game is told that this channel exists.
		ServerPlayNetworking.registerReceiver(player.connection, Answer.TYPE, (answer, context) -> {
			Waiting waiting = WAITING.get(answer.id);
			if (waiting != null && waiting.player.equals(context.player().getUUID())) waiting.answer.complete(answer);
		});
		int id = NEXT.incrementAndGet();
		CompletableFuture<Answer> answer = new CompletableFuture<>();
		WAITING.put(id, new Waiting(player.getUUID(), answer));
		answer.orTimeout(seconds, TimeUnit.SECONDS).whenComplete((done, error) -> WAITING.remove(id));
		ServerPlayNetworking.send(player, new Want(id, name));
		return answer;
	}
}
