package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The window packets of a modern server and its client, read straight from their bytes up to the item's type: a wrapper
 * would decode every stack with all its components.
 */
final class ModernWindows {

    /** {@code ClientboundContainerSetSlotPacket.PLAYER_INVENTORY} (up to 1.21.1): the slot is the inventory's own. */
    private static final int PLAYER_INVENTORY = -2;
    /** The player's own window: armor from the helmet down, the main inventory, the hotbar, the off hand. */
    private static final int HOTBAR = 36;
    private static final int BOOTS = 8;
    private static final int OFFHAND = 45;
    /** {@code Inventory}: the hotbar 0-8, the main inventory 9-35, armor from the boots up, the off hand. */
    private static final int INVENTORY_BOOTS = 36;
    private static final int INVENTORY_OFFHAND = 40;

    /** 1.21.2: every window id became a VarInt, and the inventory's own slots got a packet of their own. */
    private final boolean varIntIds;

    ModernWindows(int serverProtocol) {
        this.varIntIds = serverProtocol >= Protocols.V1_21_2;
    }

    /** The slot of the own window that is set, -1 for another window's. */
    int setSlot(Object buf, ConnectionEvents sink, long now) {
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int window = varIntIds ? ByteBufHelper.readVarInt(buf) : ByteBufHelper.readByte(buf);
            ByteBufHelper.readVarInt(buf); // state id
            int slot = ByteBufHelper.readShort(buf);
            if (window == PLAYER_INVENTORY) {
                window = 0;
                slot = windowSlot(slot);
            }
            replaced(buf, sink, now, window, slot);
            return window == 0 ? slot : -1;
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** {@code ClientboundSetPlayerInventoryPacket}, 1.21.2+. */
    int setPlayerInventory(Object buf, ConnectionEvents sink, long now) {
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int slot = windowSlot(ByteBufHelper.readVarInt(buf));
            replaced(buf, sink, now, 0, slot);
            return slot;
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** 1.21.2+: how many items of that id (the server's registry) a slot packet sets, 0 if they have anything of their own. */
    static int plain(Object buf, boolean playerInventory, int item) {
        int start = ByteBufHelper.readerIndex(buf);
        try {
            ByteBufHelper.readVarInt(buf); // the inventory's slot, or the window
            if (!playerInventory) {
                ByteBufHelper.readVarInt(buf); // state id
                ByteBufHelper.readShort(buf);
            }
            int count = ByteBufHelper.readVarInt(buf);
            return count > 0 && ByteBufHelper.readVarInt(buf) == item && ByteBufHelper.readVarInt(buf) == 0
                    && ByteBufHelper.readVarInt(buf) == 0 ? count : 0;
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** Without the stacks: the hotbar's items count as unknown until the server sets a slot. */
    int windowItems(Object buf, ConnectionEvents sink, long now) {
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int window = windowId(buf);
            sink.serverWindowItems(now, window);
            return window;
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /**
     * {@code ServerboundContainerClickPacket}. Unlike 1.8's it does not say what the client saw in the slot, so no
     * {@code clientClickedItem} comes before it.
     */
    void click(Object buf, ConnectionEvents sink, long now) {
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int window = windowId(buf);
            ByteBufHelper.readVarInt(buf); // state id
            int slot = ByteBufHelper.readShort(buf);
            int button = ByteBufHelper.readByte(buf);
            sink.clientWindowClick(now, window, slot, button, ByteBufHelper.readVarInt(buf));
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    private int windowId(Object buf) {
        return varIntIds ? ByteBufHelper.readVarInt(buf) : ByteBufHelper.readUnsignedByte(buf);
    }

    /** The reader stands at the stack: its count (0 for none), then the item's id in the server's own registry. */
    private static void replaced(Object buf, ConnectionEvents sink, long now, int window, int slot) {
        if (window == 0 && slot >= HOTBAR && slot < OFFHAND) {
            sink.serverSlotItem(now, window, slot, ByteBufHelper.readVarInt(buf) <= 0 ? ConnectionEvents.ITEM_EMPTY
                    : ByteBufHelper.readVarInt(buf) << 16);
        }
        sink.serverSetSlot(now, window, slot);
    }

    /** The own window's slot of an {@code Inventory} slot. */
    static int windowSlot(int inventory) {
        if (inventory < 9) {
            return HOTBAR + inventory;
        }
        if (inventory >= INVENTORY_BOOTS && inventory < INVENTORY_OFFHAND) {
            return BOOTS - (inventory - INVENTORY_BOOTS);
        }
        return inventory == INVENTORY_OFFHAND ? OFFHAND : inventory;
    }
}
