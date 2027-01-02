package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.spigot.engine.CopiedComponents;

/** The server writes one slot of the inventory (1.21.2+: either packet): what it writes, and what the client gets instead. */
final class SlotPacket {

    private final PacketSendEvent event;
    private final PacketWrapper<?> packet;
    final ItemStack item;

    private SlotPacket(PacketSendEvent event, PacketWrapper<?> packet, ItemStack item) {
        this.event = event;
        this.packet = packet;
        this.item = item;
    }

    /** Null for an item that a look-alike cannot have everything of. */
    static SlotPacket read(PacketSendEvent event) {
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        PacketWrapper<?> before = event.getLastUsedWrapper();
        try {
            PacketWrapper<?> packet = event.getPacketType() == PacketType.Play.Server.SET_SLOT
                    ? new WrapperPlayServerSetSlot(event) : new WrapperPlayServerSetPlayerInventory(event);
            ItemStack item = packet instanceof WrapperPlayServerSetSlot ? ((WrapperPlayServerSetSlot) packet).getItem()
                    : ((WrapperPlayServerSetPlayerInventory) packet).getStack();
            return CopiedComponents.only(item) ? new SlotPacket(event, packet, item) : null;
        } catch (RuntimeException e) {
            return null; // not an item PacketEvents knows
        } finally {
            event.setLastUsedWrapper(before);
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    void set(ItemStack other) {
        if (packet instanceof WrapperPlayServerSetSlot) {
            ((WrapperPlayServerSetSlot) packet).setItem(other);
        } else {
            ((WrapperPlayServerSetPlayerInventory) packet).setStack(other);
        }
        event.setLastUsedWrapper(packet);
        event.markForReEncode(true);
    }
}
