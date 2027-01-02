package com.rajozost.anticheat.spigot.engine.modern;

import com.github.retrooper.packetevents.util.Vector3i;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.ToolBlocks;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.ToIntFunction;

import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.constant;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.find;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.method;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.type;

/**
 * What the held item does to the block of a dig's START or FINISH ({@link ConnectionEvents#digSpeed}), asked of the
 * server's own item and block: its tool rules, plugins' items among them, are the ones the client was sent. For a
 * client of another release they are the item and the block it is shown ({@link ClientView}). Network thread, before
 * the server handles the packet; reads without a lock as {@link ModernItems} does.
 */
final class ServerDigs {

    private static final String STATE = "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase";
    private static final String BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState";
    private static final String ITEM = "net.minecraft.world.item.ItemStack";
    private static final String ITEM_TYPE = "net.minecraft.world.item.Item";

    private static final MethodHandle GET_INVENTORY = find("net.minecraft.world.entity.player.Player",
            "getInventory", "net.minecraft.world.entity.player.Inventory")
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_ITEM = find("net.minecraft.world.entity.player.Inventory",
            "getItem", ITEM, int.class).asType(MethodType.methodType(Object.class, Object.class, int.class));
    private static final MethodHandle GET_HELD = find("net.minecraft.world.entity.LivingEntity",
            "getMainHandItem", ITEM).asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_SPEED = find(ITEM, "getDestroySpeed", "float", type(BLOCK_STATE))
            .asType(MethodType.methodType(float.class, Object.class, Object.class));
    private static final MethodHandle IS_TOOL = find(ITEM, "isCorrectToolForDrops", "boolean",
            type(BLOCK_STATE)).asType(MethodType.methodType(boolean.class, Object.class, Object.class));
    private static final MethodHandle NEEDS_TOOL = find(STATE, "requiresCorrectToolForDrops", "boolean")
            .asType(MethodType.methodType(boolean.class, Object.class));
    private static final MethodHandle GET_HARDNESS = find(STATE, "getDestroySpeed", "float",
            type("net.minecraft.world.level.BlockGetter"), type("net.minecraft.core.BlockPos"))
            .asType(MethodType.methodType(float.class, Object.class, Object.class, Object.class));

    private static final MethodHandle GET_ITEM_TYPE = find(ITEM, "getItem", ITEM_TYPE)
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_ITEM_ID = find(ITEM_TYPE, "getId", "int", type(ITEM_TYPE))
            .asType(MethodType.methodType(int.class, Object.class));
    private static final MethodHandle ITEM_BY_ID = find(ITEM_TYPE, "byId", ITEM_TYPE, int.class)
            .asType(MethodType.methodType(Object.class, int.class));
    private static final MethodHandle AS_ITEM = asItem()
            .asType(MethodType.methodType(Object.class, Object.class, Object.class, int.class));

    /** {@link ToolBlocks} of each block. */
    private static final int[] FREE_SINCE = since(ToolBlocks::freeSince);
    private static final int[] HARD_SINCE = since(ToolBlocks::hardSince);
    /** In {@link Float#floatToIntBits}. */
    private static final int[] HARDNESS_BEFORE = since(block -> Float.floatToIntBits(ToolBlocks.hardnessBefore(block)));
    private static final Enchantment EFFICIENCY = Enchantment.getByKey(NamespacedKey.minecraft("efficiency"));

    private ServerDigs() {
    }

    /** Looks the handles up, so the first dig does not. */
    static void load() {
    }

    /**
     * Tells what a client of protocol {@code client}, to which {@code view} belongs, makes of it. Nothing if the block's
     * chunk is not loaded, the client has another block or item there and which is not known, or the main thread was
     * just changing what this reads.
     */
    static void tell(ConnectionEvents sink, long now, Player player, int slot, Vector3i at, ClientView view, int client) {
        World world = player.getWorld();
        int block;
        float speed;
        float hardness;
        int flags;
        try {
            Object level = ServerBlocks.level(world);
            Object[] sections = ServerBlocks.sections(level, at.getX() >> 4, at.getZ() >> 4);
            int lowest = world.getMinHeight() >> 4;
            int id = sections == null ? -1 : ServerBlocks.id(sections, lowest, at.getX(), at.getY(), at.getZ());
            int shown = id < 0 ? -1 : view.shown(id);
            Object item = shown < 0 ? null : shown(item(ServerBlocks.player(player), slot), view);
            if (item == null) {
                return;
            }
            Object state = ServerBlocks.byId(shown);
            block = ServerBlocks.block(shown);
            hardness = (float) GET_HARDNESS.invokeExact(state, level,
                    ServerBlocks.position(at.getX(), at.getY(), at.getZ()));
            hardness = client < HARD_SINCE[block] ? Float.intBitsToFloat(HARDNESS_BEFORE[block]) : hardness;
            speed = (float) GET_SPEED.invokeExact(item, state);
            boolean tool = (boolean) IS_TOOL.invokeExact(item, state);
            if (shown != id) {
                // It counts as the client's block to a tool too: ViaVersion renames what the server's tags hold.
                Object own = ServerBlocks.byId(id);
                speed = Math.max(speed, (float) GET_SPEED.invokeExact(item, own));
                tool |= (boolean) IS_TOOL.invokeExact(item, own);
            }
            if (client < Protocols.V1_21 && speed > 1.0F) {
                speed += efficiency(player, slot); // from 1.21 on the attribute mining_efficiency
            }
            int since = FREE_SINCE[block];
            boolean free = since == 0 ? !(boolean) NEEDS_TOOL.invokeExact(state) : client >= since;
            flags = free ? ConnectionEvents.DIG_DROPS | ConnectionEvents.DIG_DROPS_BY_HAND
                    : tool ? ConnectionEvents.DIG_DROPS : 0;
        } catch (RuntimeException e) {
            return; // the main thread made room for one more block in the section, or moved the item
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
        sink.digSpeed(now, block, speed, hardness, flags);
    }

    /** The server's own id of it, as {@link ClientView#item} reads them. */
    static int itemId(Material item) throws ReflectiveOperationException {
        Object of = method(ServerBlocks.MAGIC, "getItem", Material.class).invoke(null, item);
        return (Integer) method(ITEM_TYPE, "getId", type(ITEM_TYPE)).invoke(null, of);
    }

    private static Object item(Object player, int slot) throws Throwable {
        return slot < 0 ? (Object) GET_HELD.invokeExact(player)
                : (Object) GET_ITEM.invokeExact((Object) GET_INVENTORY.invokeExact(player), slot);
    }

    /** The stack as the client has it, null if that is not known. */
    private static Object shown(Object item, ClientView view) throws Throwable {
        int id = (int) GET_ITEM_ID.invokeExact((Object) GET_ITEM_TYPE.invokeExact(item));
        int shown = view.item(id);
        return shown == id ? item : shown < 0 ? null
                : (Object) AS_ITEM.invokeExact(item, (Object) ITEM_BY_ID.invokeExact(shown), 1);
    }

    /** Another item with the same components of its own; before 1.20.5 only its type says how it digs. */
    private static MethodHandle asItem() {
        Class<?> like = type("net.minecraft.world.level.ItemLike");
        try {
            return find(ITEM, "transmuteCopy", ITEM, like, int.class);
        } catch (IllegalStateException e) {
            return MethodHandles.dropArguments(ServerNames.maker(ITEM, like, int.class), 0, Object.class);
        }
    }

    private static int[] since(ToIntFunction<String> release) {
        try {
            Object blocks = constant("net.minecraft.core.registries.BuiltInRegistries", "BLOCK");
            MethodHandle name = find("net.minecraft.world.level.block.Block", "getDescriptionId",
                    "java.lang.String");
            int[] since = new int[ServerBlocks.block(ServerBlocks.STATES.length - 1) + 1];
            for (Object block : (Iterable<?>) blocks) {
                since[ServerBlockReader.blockOf(block)] = release.applyAsInt(((String) name.invoke(block))
                        .substring("block.minecraft.".length()));
            }
            return since;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    /** {@code Player.getDestroySpeed} before 1.21. */
    private static float efficiency(Player player, int slot) {
        ItemStack held = ModernItems.stack(player.getInventory(), slot);
        int level = held == null ? 0 : held.getEnchantmentLevel(EFFICIENCY);
        return level > 0 ? level * level + 1 : 0.0F;
    }
}
