package com.rajozost.anticheat.spigot.engine.legacy;

import com.github.retrooper.packetevents.util.Vector3i;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.BreakSpeed;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Writes {@link ConnectionEvents#digTarget} for a {@code C07} START or FINISH, on the connection's network thread,
 * before the server's main thread has processed the packet (so the block is still there). Reads the world and the
 * inventory off the main thread: a read that races a change can only describe the block or item wrongly, which
 * FastBreakA tolerates by comparing START and FINISH and taking the faster item.
 *
 * <p>The item is the faster of the server's held item and the item in the slot the client holds in wire order: the
 * main thread may not have processed a {@code C09} sent just before the START yet.
 */
final class DigTargets {

    private DigTargets() {
    }

    /**
     * Writes the record; returns the state ({@code id << 4 | data}) the server's world held at the block, -1 if not
     * known (NukerB). The record has no block unless the client is {@code sure} to have the same there.
     */
    static int write(ConnectionEvents sink, long now, Player player, int wireSlot, Vector3i p, boolean sure) {
        int state = state(player, p);
        ItemStack item = null;
        try {
            item = item(player, wireSlot, state >> 4);
        } catch (RuntimeException e) {
            // A concurrent change on the main thread: unknown, never judged.
            state = -1;
        }
        sink.digTarget(now, p.getX(), p.getY(), p.getZ(), sure ? state >> 4 : -1, id(item), efficiency(item));
        return state;
    }

    /** The state in the player's world, -1 if its chunk is not loaded or the main thread was just changing it. */
    @SuppressWarnings("deprecation")
    static int state(Player player, Vector3i p) {
        try {
            World world = player.getWorld();
            if (p.getY() < 0 || p.getY() > 255 || !world.isChunkLoaded(p.getX() >> 4, p.getZ() >> 4)) {
                return -1;
            }
            org.bukkit.block.Block block = world.getBlockAt(p.getX(), p.getY(), p.getZ());
            return block.getTypeId() << 4 | (block.getData() & 0xF);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /**
     * True if a START at a block the server's world holds {@code state} at ({@link #write}'s answer) may break it at once
     * on a survival client with up to {@code hasteLevel} levels of Haste, or if that is not known
     * ({@link BreakSpeed#mayBreakAtOnce}).
     */
    static boolean mayBreakAtOnce(Player player, int wireSlot, int state, int hasteLevel, int protocol) {
        if (state < 0) {
            return true;
        }
        try {
            ItemStack item = item(player, wireSlot, state >>> 4);
            return BreakSpeed.mayBreakAtOnce(state >>> 4, id(item), efficiency(item), hasteLevel, protocol);
        } catch (RuntimeException e) {
            // A concurrent change on the main thread.
            return true;
        }
    }

    /** The faster, on this block, of the server's held item and the item in the slot the client holds in wire order. */
    @SuppressWarnings("deprecation")
    private static ItemStack item(Player player, int wireSlot, int blockId) {
        PlayerInventory inventory = player.getInventory();
        ItemStack item = inventory.getItemInHand();
        if (wireSlot >= 0 && wireSlot <= 8) {
            ItemStack wire = inventory.getItem(wireSlot);
            if (BreakSpeed.damage(blockId, id(wire), efficiency(wire))
                    > BreakSpeed.damage(blockId, id(item), efficiency(item))) {
                return wire;
            }
        }
        return item;
    }

    @SuppressWarnings("deprecation")
    private static int id(ItemStack item) {
        return item == null ? 0 : item.getTypeId();
    }

    private static int efficiency(ItemStack item) {
        return item == null ? 0 : item.getEnchantmentLevel(Enchantment.DIG_SPEED);
    }
}
