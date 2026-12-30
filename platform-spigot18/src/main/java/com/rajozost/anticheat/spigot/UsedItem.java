package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.spigot.engine.ServerEngine;

/**
 * The item of a right click on a modern server, as the server's inventory has it. As the main thread applies a use on a
 * block it takes the item's components off for a moment and puts them back (CraftBukkit's {@code ItemStack.useOn}: {@code
 * restorePatch}), and a client sends the use of the item itself right after the one on the block. So the item is read
 * before the server gets the first of the two, and that holds for the second. Owned by the connection's thread.
 */
final class UsedItem {

    private static final int NONE = Integer.MIN_VALUE;
    /** The client sends both in one tick. */
    private static final long TICK_NANOS = 50_000_000L;

    final ItemCooldowns cooldowns = new ItemCooldowns();
    /** Of the use on a block that no use of the item followed yet. */
    private int slot = NONE;
    private long readNanos;
    private int item;
    private int kind;

    /** {@code USE_ITEM_ON} with the item in {@code slot}. */
    void onBlock(ServerEngine engine, Object player, int slot, long nanos) {
        read(engine, player, slot);
        this.slot = slot;
        readNanos = nanos;
    }

    /** {@code USE_ITEM} with it: {@link #item} and {@link #kind} are its own from here on. */
    void use(ServerEngine engine, Object player, int slot, long nanos) {
        if (slot != this.slot || nanos - readNanos > TICK_NANOS) {
            read(engine, player, slot);
        }
        this.slot = NONE;
    }

    private void read(ServerEngine engine, Object player, int slot) {
        item = engine.heldItem(player, slot);
        kind = engine.itemUse(player, slot);
    }

    /** {@link ServerEngine#heldItem}. */
    int item() {
        return item;
    }

    /** {@link ServerEngine#itemUse}, for a client that has answered transaction {@code acked}. */
    int kind(long acked) {
        return cooldowns.use(kind, acked);
    }
}
