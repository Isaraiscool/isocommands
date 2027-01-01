package dev.isocommands.live;

import dev.isocommands.Core;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.isocommands.ClientFiles;
import dev.isocommands.Updater;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceArgument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.block.Rotation;

/** To add a command: write a method that returns the reply, then add one line in register(). */
public final class Commands {
	static String root = "i";
	static final Map<UUID, Location> BACK = new HashMap<>();
	private static final Set<UUID> FLYING = new HashSet<>();

	private interface Action {
		String run(ServerPlayer player, CommandContext<CommandSourceStack> context) throws CommandSyntaxException;
	}

	static String register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext registries) {
		root = Live.config.command.trim();
		// Registering over an existing command would break it for everyone else.
		if (!root.matches("[a-z0-9_]+") || dispatcher.getRoot().getChild(root) != null) {
			Core.LOGGER.warn("Command name \"{}\" is invalid or already used, using /iara instead", root);
			root = "iara";
		}
		// requires() hides the command completely (tab-complete too) from everyone else.
		dispatcher.register(literal(root)
				.requires(source -> Live.isAllowed(source.getPlayer()))
				.then(command("update", Commands::update).requires(source -> Live.isMain(source.getPlayer())))
				.then(literal("whitelist").requires(source -> Live.config.allowWhitelist && Live.isMain(source.getPlayer()))
						.then(command("list", Commands::listFriends))
						.then(literal("add").then(argument("name", StringArgumentType.word())
								.suggests((context, builder) -> SharedSuggestionProvider.suggest(context.getSource().getOnlinePlayerNames(), builder))
								.executes(context -> run(context, (player, ctx) ->
										Live.addFriend(ctx.getSource().getServer(), StringArgumentType.getString(ctx, "name"))))))
						.then(literal("remove").then(argument("name", StringArgumentType.word())
								.suggests((context, builder) -> SharedSuggestionProvider.suggest(
										Live.config.whitelist.stream().map(friend -> friend.name), builder))
								.executes(context -> run(context, (player, ctx) ->
										Live.removeFriend(ctx.getSource().getServer(), StringArgumentType.getString(ctx, "name")))))))
				.then(literal("pardon").requires(source -> Live.config.allowPardon && Live.isMain(source.getPlayer()))
						.then(argument("name", StringArgumentType.word())
								.suggests((context, builder) -> SharedSuggestionProvider.suggest(
										context.getSource().getServer().getPlayerList().getBans().getUserList(), builder))
								.executes(context -> run(context, (player, ctx) ->
										Pardon.now(ctx.getSource().getServer(), StringArgumentType.getString(ctx, "name"))))
								.then(command("always", (player, ctx) ->
										Pardon.keep(ctx.getSource().getServer(), StringArgumentType.getString(ctx, "name"))))
								.then(command("stop", (player, ctx) -> Pardon.stop(StringArgumentType.getString(ctx, "name"))))))
				.then(command("fly", Commands::fly))
				.then(command("heal", Commands::heal))
				.then(command("feed", Commands::feed))
				.then(command("nightvision", Commands::nightVision))
				.then(command("sethome", Commands::setHome).requires(source -> Live.config.allowTeleports))
				.then(command("home", Commands::home).requires(source -> Live.config.allowTeleports))
				.then(command("back", Commands::back).requires(source -> Live.config.allowTeleports))
				.then(literal("orbital").requires(source -> Live.config.allowOrbital)
						.then(command("nuke", (player, context) -> giveRod(player, true)).requires(source -> Orbital.nuke))
						.then(command("stab", (player, context) -> giveRod(player, false))))
				.then(literal("give").requires(source -> Live.config.allowItems)
						.then(argument("item", ItemArgument.item(registries))
								.executes(context -> run(context, (player, ctx) -> give(player, ctx, 1)))
								.then(argument("amount", IntegerArgumentType.integer(1, 2304))
										.executes(context -> run(context, (player, ctx) ->
												give(player, ctx, IntegerArgumentType.getInteger(ctx, "amount")))))))
				.then(literal("enchant").requires(source -> Live.config.allowItems)
						.then(argument("enchantment", ResourceArgument.resource(registries, Registries.ENCHANTMENT))
								.executes(context -> run(context, (player, ctx) -> enchant(player, ctx, 1)))
								.then(argument("level", IntegerArgumentType.integer(0, Enchantment.MAX_LEVEL))
										.executes(context -> run(context, (player, ctx) ->
												enchant(player, ctx, IntegerArgumentType.getInteger(ctx, "level")))))))
				.then(literal("schem").requires(source -> Live.config.allowSchematics)
						.then(command("list", Commands::listSchematics))
						.then(command("undo", (player, context) -> Paster.undo(player)))
						.then(command("cancel", (player, context) -> Paster.cancel(player)))
						.then(literal("paste").then(argument("name", StringArgumentType.string())
								.suggests((context, builder) -> allSchematics(context.getSource().getPlayerOrException()).thenCompose(names -> {
									names.stream().map(StringArgumentType::escapeIfRequired)
											.filter(name -> name.toLowerCase().contains(builder.getRemainingLowerCase().replace("\"", "")))
											.forEach(builder::suggest);
									return builder.buildFuture();
								}))
								.executes(context -> run(context, (player, ctx) -> paste(player, ctx, 0, false)))
								.then(rotation("0", 0)).then(rotation("90", 1)).then(rotation("180", 2)).then(rotation("270", 3)))))
				.then(command("stasis", (player, context) -> Stasis.giveItems(player))
						.requires(source -> Live.config.allowStasis))
				.then(command("neverdie", (player, context) -> Stasis.giveNeverDie(player)).requires(source -> Live.config.allowNeverDie))
				.then(command("nulls", (player, context) -> player.getInventory().add(Nulls.horn(player.registryAccess()))
						? "Look at someone and blow the horn" : "Your inventory is full").requires(source -> Live.config.allowNulls))
				.then(literal("smite").then(argument("player", EntityArgument.player())
						.executes(context -> run(context, Commands::smite)))));
		return root;
	}

	private static LiteralArgumentBuilder<CommandSourceStack> command(String name, Action action) {
		return literal(name).executes(context -> run(context, action));
	}

	private static int run(CommandContext<CommandSourceStack> context, Action action) throws CommandSyntaxException {
		ServerPlayer player = context.getSource().getPlayerOrException();
		String reply = action.run(player, context);
		// false = reply only to the player, don't broadcast to ops or the console.
		context.getSource().sendSuccess(() -> Component.literal(reply), false);
		if (Live.config.logUses) {
			Core.LOGGER.info("{} used /{}", player.getGameProfile().name(), context.getInput());
		}
		return 1;
	}

	/** Clockwise. Adding "air" also clears the space the schematic leaves empty. */
	private static LiteralArgumentBuilder<CommandSourceStack> rotation(String name, int quarterTurns) {
		return literal(name).executes(context -> run(context, (player, ctx) -> paste(player, ctx, quarterTurns, false)))
				.then(literal("air").executes(context -> run(context, (player, ctx) -> paste(player, ctx, quarterTurns, true))));
	}

	private static String paste(ServerPlayer player, CommandContext<CommandSourceStack> context, int quarterTurns, boolean air) {
		return Paster.paste(player, StringArgumentType.getString(context, "name"), Rotation.values()[quarterTurns], air);
	}

	private static String listSchematics(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		allSchematics(player).thenAcceptAsync(names -> player.sendSystemMessage(Component.literal(names.isEmpty()
				? "No schematics yet. Save one with Litematica, or put it in the schematics folder of your own game"
				: String.join(", ", names))), player.level().getServer());
		return "Your schematics:";
	}

	/** The ones in the player's own game, then the ones on the server. */
	private static CompletableFuture<List<String>> allSchematics(ServerPlayer player) {
		List<String> here = Schematic.names();
		if (!Paster.canUpload(player)) return CompletableFuture.completedFuture(here);
		return ClientFiles.list(player).thenApply(theirs -> Stream.concat(theirs.stream(), here.stream()).distinct().toList());
	}

	private static String update(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		Updater.checkNow(player.level().getServer(), reply -> player.sendSystemMessage(Component.literal(reply)));
		return "Checking for updates";
	}

	private static String fly(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		boolean fly = !(FLYING.contains(player.getUUID()) && player.getAbilities().mayfly);
		if (!fly) {
			stopFly(player);
			return "Fly off";
		}
		FLYING.add(player.getUUID());
		restoreFly(player);
		return "Fly on";
	}

	static void stopFly(ServerPlayer player) {
		if (!FLYING.remove(player.getUUID())) return;
		player.gameMode.getGameModeForPlayer().updatePlayerAbilities(player.getAbilities());
		player.onUpdateAbilities();
	}

	/** Dying or rejoining resets flight, so put it back. */
	static void restoreFly(ServerPlayer player) {
		if (!FLYING.contains(player.getUUID())) return;
		player.getAbilities().mayfly = true;
		player.onUpdateAbilities();
	}

	private static String listFriends(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		if (Live.config.whitelist.isEmpty()) return "Nobody else can use /" + root;
		return Live.config.whitelist.stream().map(friend -> friend.name).collect(Collectors.joining(", "));
	}

	private static String heal(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		player.setHealth(player.getMaxHealth());
		player.clearFire();
		return "Healed";
	}

	private static String feed(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		player.getFoodData().setFoodLevel(20);
		player.getFoodData().setSaturation(20);
		return "Fed";
	}

	private static String nightVision(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		if (player.removeEffect(MobEffects.NIGHT_VISION)) return "Night vision off";
		player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, MobEffectInstance.INFINITE_DURATION, 0, false, false));
		return "Night vision on";
	}

	private static String setHome(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		Live.setHome(player);
		return "Home set";
	}

	private static String home(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		Location home = Live.home(player);
		if (home == null) return "No home yet, use /" + root + " sethome";
		return teleport(player, home, "Welcome home");
	}

	private static String back(ServerPlayer player, CommandContext<CommandSourceStack> context) {
		Location back = BACK.get(player.getUUID());
		if (back == null) return "Nowhere to go back to";
		return teleport(player, back, "Sent back");
	}

	private static String teleport(ServerPlayer player, Location target, String reply) {
		Location from = Location.of(player);
		if (!target.send(player)) return "Couldn't teleport there";
		BACK.put(player.getUUID(), from);
		return reply;
	}

	private static String giveRod(ServerPlayer player, boolean nuke) {
		return player.getInventory().add(Orbital.rod(nuke)) ? "Aim and right-click to fire" : "Your inventory is full";
	}

	private static String give(ServerPlayer player, CommandContext<CommandSourceStack> context, int amount) throws CommandSyntaxException {
		ItemStack sample = ItemArgument.getItem(context, "item").createItemStack(1);
		if (!sample.getComponentsPatch().isEmpty()) BoostedItems.markSpecial(sample);
		int given = 0;
		while (given < amount) {
			int size = Math.min(amount - given, sample.getMaxStackSize());
			ItemStack stack = sample.copyWithCount(size);
			player.getInventory().add(stack);
			given += size - stack.getCount();
			if (!stack.isEmpty()) break;
		}
		String reply = "Got " + given + " " + sample.getHoverName().getString();
		return given < amount ? reply + ", your inventory is full" : reply;
	}

	/** Works on any item and past the normal max level. Level 0 removes the enchantment. */
	private static String enchant(ServerPlayer player, CommandContext<CommandSourceStack> context, int level) throws CommandSyntaxException {
		ItemStack held = player.getMainHandItem();
		if (held.isEmpty()) return "Hold an item first";
		Holder<Enchantment> enchantment = ResourceArgument.getEnchantment(context, "enchantment");
		BoostedItems.enchant(held, enchantment, level);
		return level == 0 ? "Enchantment removed" : "Added " + Enchantment.getFullname(enchantment, level).getString();
	}

	/** Lightning for show: no damage, no fire. */
	private static String smite(ServerPlayer player, CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		ServerPlayer target = EntityArgument.getPlayer(context, "player");
		LightningBolt bolt = EntityTypes.LIGHTNING_BOLT.create(target.level(), EntitySpawnReason.COMMAND);
		if (bolt == null) return "Lightning failed";
		bolt.setVisualOnly(true);
		bolt.setPos(target.position());
		target.level().addFreshEntity(bolt);
		return "Smited " + target.getGameProfile().name();
	}
}
