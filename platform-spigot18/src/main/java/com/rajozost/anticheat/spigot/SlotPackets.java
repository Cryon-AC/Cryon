package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;

/** What a 1.8 server's slot packets say of the player's own inventory, read from the buffer. */
final class SlotPackets {

    private SlotPackets() {
    }

    /**
     * 1.8 S2F: byte window id, short slot, then the stack (short id, -1 for none; byte count, short damage, NBT). A
     * replaced held stack ends item use. A hotbar stack's item comes first: a 1.9+ client's attack charge survives the
     * same item ({@code AttackCharge}), and a use sent before the client has another one is not of it ({@code SureUse}).
     * True if it replaces the stack in hand of a client up to 1.8.9.
     */
    static boolean setSlot(PacketSendEvent event, ConnectionEvents sink, long now, Session session) {
        PlayerContext player = session.context();
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int windowId = ByteBufHelper.readByte(buf);
            int slot = ByteBufHelper.readShort(buf);
            if (windowId > 0) {
                session.items.otherWindow();
            } else if (windowId == 0 && slot >= OwnItems.FIRST_SLOT && slot <= ItemKeys.HOTBAR_LAST_SLOT) {
                int at = ByteBufHelper.readerIndex(buf);
                session.items.slot(slot, ByteBufHelper.readShort(buf) == OwnItems.ARROW,
                        player.latency().sentSequence());
                if (slot >= ItemKeys.HOTBAR_FIRST_SLOT) {
                    ByteBufHelper.readerIndex(buf, at);
                    hotbarStack(buf, new WireStack(), sink, now, slot);
                }
            }
            sink.serverSetSlot(now, windowId, slot);
            return windowId == 0 && slot == ItemKeys.HOTBAR_FIRST_SLOT + player.hand().heldSlot()
                    && !Protocols.newerThan18(player.protocol());
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /**
     * 1.8 S30: unsigned byte window id, short count, then the stacks. What window 0's hotbar holds comes first.
     */
    static void windowItems(PacketSendEvent event, ConnectionEvents sink, long now, Session session) {
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        int windowId;
        try {
            windowId = ByteBufHelper.readUnsignedByte(buf);
            if (windowId == 0) {
                int slots = Math.min(ByteBufHelper.readShort(buf), ItemKeys.HOTBAR_LAST_SLOT + 1);
                WireStack stack = new WireStack();
                boolean readable = true;
                long arrows = 0L;
                for (int slot = 0; slot < slots && readable; slot++) {
                    readable = slot < ItemKeys.HOTBAR_FIRST_SLOT ? stack.readable(buf)
                            : hotbarStack(buf, stack, sink, now, slot);
                    arrows |= readable && slot >= OwnItems.FIRST_SLOT && stack.id == OwnItems.ARROW ? 1L << slot : 0L;
                }
                session.items.window(arrows, readable, session.context().latency().sentSequence());
            } else {
                session.items.otherWindow();
            }
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
        sink.serverWindowItems(now, windowId);
    }

    /**
     * The hotbar stack at the reader index, before the packet it is in: its item and its Knockback.
     * False if its NBT cannot be read, nor then what follows: those slots count as unknown, which only judges less.
     */
    private static boolean hotbarStack(Object buf, WireStack stack, ConnectionEvents sink, long now, int slot) {
        if (!stack.readable(buf)) {
            return false;
        }
        sink.serverSlotItem(now, 0, slot, ItemKeys.key(stack.id, stack.damage));
        if (ItemKeys.hitsWithKnockback(stack)) {
            sink.serverSlotKnockback(now, slot);
        }
        return true;
    }
}
