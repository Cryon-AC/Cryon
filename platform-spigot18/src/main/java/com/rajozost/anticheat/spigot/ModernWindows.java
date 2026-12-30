package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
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
    /** {@code MenuType}: {@code generic_9x1} is 0, {@code generic_9x6} is 5. */
    private static final int CHEST_ROWS = 6;
    private static final int COLUMNS = 9;
    /** {@code ClickType.QUICK_MOVE}: a shift-click. */
    private static final int QUICK_MOVE = 1;
    private static final int EMPTY = -1;

    /** 1.21.2: every window id became a VarInt, and the inventory's own slots got a packet of their own. */
    private final boolean varIntIds;
    /** 1.21.5: a click's stacks are an item, a count and hashes ({@code HashedStack}). */
    private final boolean hashedStacks;
    /** {@code MenuType.SHULKER_BOX}. */
    private final int shulkerBox;
    private final ClientVersion items;

    ModernWindows(int serverProtocol) {
        this.varIntIds = serverProtocol >= Protocols.V1_21_2;
        this.hashedStacks = serverProtocol >= Protocols.V1_21_5;
        this.shulkerBox = serverProtocol >= Protocols.V26_4 ? 21 : 20;
        this.items = ClientVersion.getById(serverProtocol);
    }

    /** {@code ClientboundOpenScreenPacket}, up to the title. */
    void open(Object buf, ConnectionEvents sink, long now) {
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int window = ByteBufHelper.readVarInt(buf);
            int slots = chestSlots(ByteBufHelper.readVarInt(buf));
            if (slots > 0) {
                sink.serverChestSlots(now, slots);
            }
            sink.serverOpenWindow(now, window);
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** The slots of a window laid out as a chest, 0 for any other. */
    private int chestSlots(int menu) {
        return menu < CHEST_ROWS ? (menu + 1) * COLUMNS : menu == shulkerBox ? 3 * COLUMNS : 0;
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
     * {@code ServerboundContainerClickPacket}. Unlike 1.8's it does not say what the client saw in the slot, but what
     * every slot the click changed holds now. A shift-click moves one item, so whatever these hold is that item; one
     * that changed none moved nothing, which 1.8 sends as an empty slot. For the other clicks no {@code
     * clientClickedItem} comes before it, and for none of a client up to 1.16.5: ViaVersion says it changed nothing.
     */
    void click(Object buf, int clientProtocol, ConnectionEvents sink, long now) {
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int window = windowId(buf);
            ByteBufHelper.readVarInt(buf); // state id
            int slot = ByteBufHelper.readShort(buf);
            int button = ByteBufHelper.readByte(buf);
            int mode = ByteBufHelper.readVarInt(buf);
            if (mode == QUICK_MOVE && clientProtocol >= Protocols.V1_17) {
                sink.clientClickedItem(now, movedItem(buf));
            }
            sink.clientWindowClick(now, window, slot, button, mode);
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** The reader stands at the changed slots: the item of the first that holds one, or {@link #EMPTY}. */
    private int movedItem(Object buf) {
        for (int left = ByteBufHelper.readVarInt(buf); left > 0; left--) {
            ByteBufHelper.readShort(buf); // the slot
            if (hashedStacks ? ByteBufHelper.readBoolean(buf) : ByteBufHelper.readVarInt(buf) > 0) {
                return oldId(ByteBufHelper.readVarInt(buf));
            }
        }
        return EMPTY;
    }

    /** The number of an item that had one, up to 1.12. The others keep the server's id, out of the way of those. */
    private int oldId(int item) {
        ItemType type = ItemTypes.getById(items, item);
        int old = type == null ? EMPTY : type.getId(ClientVersion.V_1_8);
        return old > 0 ? old : item << 16;
    }

    private int windowId(Object buf) {
        return varIntIds ? ByteBufHelper.readVarInt(buf) : ByteBufHelper.readUnsignedByte(buf);
    }

    /** The reader stands at the stack: its count (0 for none), then the item's id in the server's own registry. */
    private static void replaced(Object buf, ConnectionEvents sink, long now, int window, int slot) {
        if (window == 0 && slot >= HOTBAR && slot <= OFFHAND) {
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
