package dev.isocommands;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/** The part of the mod that can be replaced while the server runs. Raise Core.API whenever this changes. */
public interface LivePart {
	void start();

	void stop();

	/** True while swapping would cut something short. */
	boolean busy();

	/** Returns the name of the command it registered. */
	String register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext registries);

	void tick(MinecraftServer server);

	void joined(ServerPlayer player, MinecraftServer server);

	/** The player turned out to have this mod in their own game. Comes shortly after joined. */
	void clientModFound(ServerPlayer player);

	void respawned(ServerPlayer player);

	void died(ServerPlayer player);

	/** Returns true if the item did something special, which stops its normal use. */
	boolean useItem(ServerPlayer player, ItemStack stack);

	boolean holdsLinkedTotem(ServerPlayer player);

	void totemPopped(ServerPlayer player);

	void droppingAll(Inventory inventory);

	void entityLoaded(Entity entity);

	/** attacker is null for things like falling. */
	boolean allowDamage(LivingEntity victim, Entity attacker);

	boolean allowDeath(LivingEntity entity);
}
