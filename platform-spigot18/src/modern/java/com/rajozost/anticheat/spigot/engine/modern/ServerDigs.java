package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;

import static com.rajozost.anticheat.spigot.engine.modern.ServerBlockReader.type;

/**
 * What the held item does to the block of a dig's START or FINISH ({@link ConnectionEvents#digSpeed}), asked of the
 * server's own item and block: its tool rules, plugins' items among them, are the ones the client was sent. Network
 * thread, before the server handles the packet; reads without a lock as {@link ModernItems} does.
 */
final class ServerDigs {

    private static final String STATE = "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase";
    private static final String BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState";
    private static final String ITEM = "net.minecraft.world.item.ItemStack";

    private static final MethodHandle GET_INVENTORY = ServerBlocks.find("net.minecraft.world.entity.player.Player",
            "getInventory", "net.minecraft.world.entity.player.Inventory")
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_ITEM = ServerBlocks.find("net.minecraft.world.entity.player.Inventory",
            "getItem", ITEM, int.class).asType(MethodType.methodType(Object.class, Object.class, int.class));
    private static final MethodHandle GET_HELD = ServerBlocks.find("net.minecraft.world.entity.LivingEntity",
            "getMainHandItem", ITEM).asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_SPEED = ServerBlocks.find(ITEM, "getDestroySpeed", "float", type(BLOCK_STATE))
            .asType(MethodType.methodType(float.class, Object.class, Object.class));
    private static final MethodHandle IS_TOOL = ServerBlocks.find(ITEM, "isCorrectToolForDrops", "boolean",
            type(BLOCK_STATE)).asType(MethodType.methodType(boolean.class, Object.class, Object.class));
    private static final MethodHandle NEEDS_TOOL = ServerBlocks.find(STATE, "requiresCorrectToolForDrops", "boolean")
            .asType(MethodType.methodType(boolean.class, Object.class));
    private static final MethodHandle GET_HARDNESS = ServerBlocks.find(STATE, "getDestroySpeed", "float",
            type("net.minecraft.world.level.BlockGetter"), type("net.minecraft.core.BlockPos"))
            .asType(MethodType.methodType(float.class, Object.class, Object.class, Object.class));

    private static final Enchantment EFFICIENCY = Enchantment.getByKey(NamespacedKey.minecraft("efficiency"));

    private ServerDigs() {
    }

    /** Looks the handles up, so the first dig does not. */
    static void load() {
    }

    /** Tells it, unless the block's chunk is not loaded or the main thread was just changing what it reads. */
    static void tell(ConnectionEvents sink, long now, Player player, int slot, int x, int y, int z, int protocol) {
        World world = player.getWorld();
        int block;
        float speed;
        float hardness;
        int flags;
        try {
            Object level = ServerBlocks.level(world);
            Object[] sections = ServerBlocks.sections(level, x >> 4, z >> 4);
            int lowest = world.getMinHeight() >> 4;
            Object state = sections == null ? null : ServerBlocks.at(sections, lowest, x, y, z);
            if (state == null) {
                return;
            }
            block = ServerBlocks.block(ServerBlocks.id(sections, lowest, x, y, z));
            hardness = (float) GET_HARDNESS.invokeExact(state, level, ServerBlocks.position(x, y, z));
            Object item = item(ServerBlocks.player(player), slot);
            speed = (float) GET_SPEED.invokeExact(item, state);
            if (protocol < Protocols.V1_21 && speed > 1.0F) {
                speed += efficiency(player, slot); // from 1.21 on the attribute mining_efficiency
            }
            flags = !(boolean) NEEDS_TOOL.invokeExact(state)
                    ? ConnectionEvents.DIG_DROPS | ConnectionEvents.DIG_DROPS_BY_HAND
                    : (boolean) IS_TOOL.invokeExact(item, state) ? ConnectionEvents.DIG_DROPS : 0;
        } catch (RuntimeException e) {
            return; // the main thread made room for one more block in the section, or moved the item
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
        sink.digSpeed(now, block, speed, hardness, flags);
    }

    private static Object item(Object player, int slot) throws Throwable {
        return slot < 0 ? (Object) GET_HELD.invokeExact(player)
                : (Object) GET_ITEM.invokeExact((Object) GET_INVENTORY.invokeExact(player), slot);
    }

    /** {@code Player.getDestroySpeed} before 1.21. */
    private static float efficiency(Player player, int slot) {
        ItemStack held = ModernItems.stack(player.getInventory(), slot);
        int level = held == null ? 0 : held.getEnchantmentLevel(EFFICIENCY);
        return level > 0 ? level * level + 1 : 0.0F;
    }
}
