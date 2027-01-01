package dev.isocommands.test;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.isocommands.live.Config;
import dev.isocommands.live.Live;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.effect.MobEffects;

public class IsoCommandsTest {
	private static void run(ServerPlayer player, String command) {
		try {
			player.level().getServer().getCommands().getDispatcher().execute(command, player.createCommandSourceStack());
		} catch (CommandSyntaxException e) {
			throw new RuntimeException(command + ": " + e.getMessage(), e);
		}
	}

	private static void check(boolean ok, String what) {
		if (!ok) throw new IllegalStateException("FAILED: " + what);
	}

	/** Aims at the sky, so nothing is really hit. For anyone not allowed the rod does nothing special. */
	private static boolean fires(ServerPlayer player) {
		return fires(player, false);
	}

	private static boolean fires(ServerPlayer player, boolean nuke) {
		player.setXRot(-90);
		ItemStack before = player.getMainHandItem();
		player.setItemInHand(InteractionHand.MAIN_HAND, dev.isocommands.live.Orbital.rod(nuke));
		var result = net.fabricmc.fabric.api.event.player.UseItemCallback.EVENT.invoker().interact(player, player.level(), InteractionHand.MAIN_HAND);
		player.setItemInHand(InteractionHand.MAIN_HAND, before);
		return result == net.minecraft.world.InteractionResult.SUCCESS;
	}

	private static boolean blocked(ServerPlayer player) {
		try {
			player.level().getServer().getCommands().getDispatcher().execute("i heal", player.createCommandSourceStack());
			return false;
		} catch (CommandSyntaxException e) {
			return true;
		}
	}

	@GameTest
	public void everything(GameTestHelper helper) {
		ServerPlayer owner = FakePlayer.get(helper.getLevel(), new GameProfile(UUID.randomUUID(), "OwnerTest"));
		ServerPlayer other = FakePlayer.get(helper.getLevel(), new GameProfile(UUID.randomUUID(), "OtherTest"));
		try {
			var file = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("isocommands.json");
			java.nio.file.Files.writeString(file, "{\"username\":\"OldName\",\"logUses\":true}");
			Config old = Config.load();
			String text = java.nio.file.Files.readString(file);
			check(old.username.equals("OldName") && old.logUses && old.allowItems && !old.allowTeleports, "old config keeps its values");
			java.nio.file.Files.writeString(file, "{\"username\":\"\",\"uuid\":\"\"}");
			check(Config.load().username.equals("Isaraiscool"), "a blank name from an old version is filled in");
			java.nio.file.Files.writeString(file, "{\"username\":\"\",\"uuid\":\"\",\"installMods\":true}");
			check(Config.load().username.isEmpty(), "a name the owner cleared stays cleared");
			java.nio.file.Files.writeString(file, "{broken");
			Config broken = Config.load();
			check(broken.username.isEmpty() && broken.whitelist.isEmpty(), "a broken config lets nobody in");
			java.nio.file.Files.writeString(file, "{\"whitelist\":[]}");
			check(Config.load().whitelist.isEmpty(), "a friend the owner removed stays removed");
			java.nio.file.Files.delete(file);
			check(Config.load().whitelist.size() == 1 && Config.load().whitelist.getFirst().name.equals("isobarrr"), "a new config has the built-in friend");
			check(text.contains("OldName") && text.contains("\"allowStasis\": true"), "old config gains new settings");
		} catch (java.io.IOException e) {
			throw new IllegalStateException(e);
		}
		Live.config = new Config();
		check(blocked(owner), "blank config lets nobody in");
		Live.config.whitelist.clear();
		Live.config.uuid = owner.getUUID().toString();
		check(blocked(owner) != helper.getLevel().getServer().usesAuthentication(), "unverified accounts are refused");
		Live.config.allowOfflineMode = true;
		check(Live.config.requireClientMod && blocked(owner), "the right account without the mod in its game is refused");
		Live.config.requireClientMod = false;
		check(blocked(other), "other players are refused");
		var tree = owner.level().getServer().getCommands().getDispatcher().getRoot().getChild("i");
		check(!tree.getChild("whitelist").canUse(owner.createCommandSourceStack()), "/i whitelist is off by default");
		Live.config.allowWhitelist = true;
		ServerPlayer mock = helper.makeMockServerPlayerInLevel();
		String friendName = mock.getGameProfile().name();
		// Other tests add players with the same name, so use the one the server finds.
		ServerPlayer friend = mock.level().getServer().getPlayerList().getPlayerByName(friendName);
		friend.setGameMode(net.minecraft.world.level.GameType.SURVIVAL); // creative can always fly
		check(blocked(friend), "a friend is refused before being added");
		run(owner, "i whitelist add " + friendName);
		check(!blocked(friend) && blocked(other), "only the added friend gets in");
		check(Config.load().whitelist.getFirst().uuid.equals(friend.getUUID().toString()), "the friend is saved with their account id");
		check(!tree.getChild("whitelist").canUse(friend.createCommandSourceStack()) && !tree.getChild("update").canUse(friend.createCommandSourceStack()),
				"friends can't add people or update");
		var server = owner.level().getServer();
		var bans = server.getPlayerList().getBans();
		var banned = new net.minecraft.server.players.NameAndId(UUID.randomUUID(), "BannedTest");
		var bystander = new net.minecraft.server.players.NameAndId(UUID.randomUUID(), "StaysBanned");
		bans.add(new net.minecraft.server.players.UserBanListEntry(bystander));
		Runnable ban = () -> bans.add(new net.minecraft.server.players.UserBanListEntry(banned, null, "SomeMod", null, "cheating"));
		check(!tree.getChild("pardon").canUse(friend.createCommandSourceStack()), "friends can't pardon");
		ban.run();
		check(bans.isBanned(banned), "the test ban works");
		run(owner, "i pardon bannedtest");
		check(!bans.isBanned(banned), "pardon");
		ban.run();
		new Live().tick(server);
		check(bans.isBanned(banned), "nobody is pardoned automatically by default");
		run(owner, "i pardon BannedTest always");
		check(!bans.isBanned(banned) && Config.load().alwaysPardon.contains("BannedTest"), "always pardons now and is saved");
		ban.run();
		Live started = new Live(); // what a restart and a live update both create
		started.tick(server);
		check(!bans.isBanned(banned), "pardoned at a start or update");
		ban.run();
		started.tick(server);
		check(bans.isBanned(banned), "only once per start");
		Live.config.allowPardon = false;
		new Live().tick(server);
		check(bans.isBanned(banned) && !tree.getChild("pardon").canUse(owner.createCommandSourceStack()), "allowPardon false turns it all off");
		Live.config.allowPardon = true;
		run(owner, "i pardon BannedTest stop");
		new Live().tick(server);
		check(bans.isBanned(banned) && bans.isBanned(bystander), "stop ends it, and others were never pardoned");
		bans.remove(banned);
		bans.remove(bystander);
		Live.config.allowTeleports = true;
		owner.setPos(10, 100, 10);
		run(owner, "i sethome");
		friend.setPos(20, 110, 20);
		check(Live.config.whitelist.getFirst().home == null, "a friend has no home yet");
		run(friend, "i sethome");
		check(Live.config.home.x() == 10 && Live.config.whitelist.getFirst().home.x() == 20, "homes are separate");
		Live.config.allowTeleports = false;
		run(friend, "i fly");
		check(friend.getAbilities().mayfly && !owner.getAbilities().mayfly, "flying is separate");
		check(!fires(other) && fires(friend), "only the main player and the whitelist can fire an orbital rod");
		check(!tree.canUse(other.createCommandSourceStack()) && tree.canUse(friend.createCommandSourceStack()), "and only they can get one");
		boolean nuke = dev.isocommands.live.Orbital.nuke;
		for (boolean has : new boolean[] {false, true}) {
			dev.isocommands.live.Orbital.nuke = has;
			check(tree.getChild("orbital").getChild("nuke").canUse(owner.createCommandSourceStack()) == has && fires(owner, true) == has,
					"the nuke only exists in the copy that has it: " + has);
		}
		dev.isocommands.live.Orbital.nuke = nuke;
		run(owner, "i whitelist remove " + friendName);
		check(!fires(friend), "a removed friend's rod is a normal fishing rod");
		check(blocked(friend) && !friend.getAbilities().mayfly, "a removed friend loses access and stops flying");
		mock.level().getServer().getPlayerList().remove(mock);

		owner.setHealth(3);
		run(owner, "i heal");
		check(owner.getHealth() == owner.getMaxHealth(), "heal");
		owner.getFoodData().setFoodLevel(2);
		run(owner, "i feed");
		check(owner.getFoodData().getFoodLevel() == 20, "feed");
		run(owner, "i fly");
		check(owner.getAbilities().mayfly, "fly on");
		run(owner, "i fly");
		check(!owner.getAbilities().mayfly, "fly off");
		run(owner, "i nightvision");
		check(owner.hasEffect(MobEffects.NIGHT_VISION), "night vision on");
		run(owner, "i nightvision");
		check(!owner.hasEffect(MobEffects.NIGHT_VISION), "night vision off");

		check(!owner.level().getServer().getCommands().getDispatcher().getRoot().getChild("i").getChild("home")
				.canUse(owner.createCommandSourceStack()), "teleports are off by default");
		Live.config.allowTeleports = true;
		owner.setPos(10, 100, 10);
		run(owner, "i sethome");
		owner.setPos(50, 120, 50);
		run(owner, "i home");
		check(owner.getX() == 10 && owner.getY() == 100, "home, at " + owner.position());
		run(owner, "i back");
		check(owner.getX() == 50 && owner.getY() == 120, "back, at " + owner.position());
		owner.getInventory().clearContent();
		run(owner, "i give diamond 100");
		check(owner.getInventory().countItem(Items.DIAMOND) == 100, "give 100");
		run(owner, "i give diamond_sword 99");
		check(owner.getInventory().countItem(Items.DIAMOND_SWORD) == 34, "give stops when full");
		owner.getInventory().clearContent();
		run(owner, "i enchant sharpness 10");
		owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_SWORD));
		run(owner, "i enchant sharpness 10");
		check(owner.getMainHandItem().getEnchantments().entrySet().stream().anyMatch(e -> e.getIntValue() == 10), "enchant");
		run(owner, "i enchant sharpness 0");
		check(owner.getMainHandItem().getEnchantments().isEmpty(), "remove enchant");
		run(owner, "i orbital stab");
		check(owner.getInventory().countItem(Items.FISHING_ROD) == 1, "orbital rod");

		// On death the rod, /i enchants and special /i give items turn normal. Real enchants stay.
		owner.getInventory().clearContent();
		ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
		var enchants = owner.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
		sword.enchant(enchants.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.SHARPNESS), 3);
		sword.enchant(enchants.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.LOOTING), 2);
		ItemStack legit = sword.copy();
		owner.setItemInHand(InteractionHand.MAIN_HAND, sword);
		run(owner, "i enchant sharpness 200");
		run(owner, "i enchant sharpness 255");
		run(owner, "i enchant fire_aspect 50");
		run(owner, "i orbital stab");
		run(owner, "i give bow[enchantments={power:100}]");
		var inventory = owner.getInventory();
		dev.isocommands.live.BoostedItems.normalizeAll(inventory);
		check(ItemStack.matches(owner.getMainHandItem(), legit), "sword back to its real enchants: " + owner.getMainHandItem().getComponentsPatch());
		check(inventory.contains(stack -> ItemStack.matches(stack, new ItemStack(Items.FISHING_ROD))), "rod becomes plain");
		check(inventory.contains(stack -> ItemStack.matches(stack, new ItemStack(Items.BOW))), "bow becomes plain");
		// And through the real drop path, which is where the mixin hooks in.
		inventory.clearContent();
		run(owner, "i orbital stab");
		owner.setPos(helper.absoluteVec(new net.minecraft.world.phys.Vec3(1, 2, 1)));
		inventory.dropAll();
		var drops = owner.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, owner.getBoundingBox().inflate(5));
		check(drops.size() == 1 && ItemStack.matches(drops.getFirst().getItem(), new ItemStack(Items.FISHING_ROD)), "dropped rod is plain: " + drops);
		drops.getFirst().discard();

		ServerPlayer target = helper.makeMockServerPlayerInLevel();
		System.out.println("SMITE target spawned at " + target.position() + " in " + target.level() + ", test level " + helper.getLevel());
		target.setPos(helper.absoluteVec(new net.minecraft.world.phys.Vec3(1, 2, 1)));
		run(owner, "i smite " + target.getGameProfile().name());
		check(!helper.getLevel().getEntitiesOfClass(net.minecraft.world.entity.LightningBolt.class,
				target.getBoundingBox().inflate(3)).isEmpty(), "smite");
		target.level().getServer().getPlayerList().remove(target);
		helper.succeed();
	}
}
