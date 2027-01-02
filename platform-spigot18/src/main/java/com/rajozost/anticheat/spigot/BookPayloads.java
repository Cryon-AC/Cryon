package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.UnpooledByteBufAllocationHelper;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPluginMessage;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;

/**
 * The book in a 1.8 book edit ({@code MC|BEdit}) or signing ({@code MC|BSign}) plugin message, for CrasherC: page
 * count, longest page and title length. The payload is one item stack in the 1.8 slot format; at most 32767 bytes
 * (the server's own payload limit), so reading it is bounded.
 */
final class BookPayloads {

    static final String EDIT = "MC|BEdit";
    static final String SIGN = "MC|BSign";

    /** From the server: the client opens the written book in its hand ({@code NetHandlerPlayClient.handleCustomPayload}). */
    private static final String OPEN = "MC|BOpen";

    private BookPayloads() {
    }

    static boolean isBook(String channel) {
        return EDIT.equals(channel) || SIGN.equals(channel);
    }

    /** Whether a packet to a 1.8 client puts the sign editor or a book on its screen, where a window may be. */
    static boolean coversWindow(PacketSendEvent event) {
        PacketTypeCommon type = event.getPacketType();
        return type == PacketType.Play.Server.OPEN_SIGN_EDITOR || type == PacketType.Play.Server.PLUGIN_MESSAGE
                && OPEN.equals(new WrapperPlayServerPluginMessage(event).getChannelName());
    }

    /** True if the book failed CrasherC. A payload that is not a readable item fails too (a legit client's always reads). */
    static boolean judge(CrasherChecks crasher, PlayerContext player, byte[] data) {
        if (data == null || data.length == 0) {
            return false;
        }
        int pages;
        int longest = 0;
        int title;
        try {
            PacketWrapper<?> wrapper = PacketWrapper.createUniversalPacketWrapper(
                    UnpooledByteBufAllocationHelper.wrappedBuffer(data), ServerVersion.V_1_8_8);
            ItemStack item = wrapper.readItemStack();
            NBTCompound tag = item == null ? null : item.getNBT();
            if (tag == null) {
                return false;
            }
            NBTList<NBTString> list = tag.getStringListTagOrNull("pages");
            pages = list == null ? 0 : list.size();
            for (int i = 0; i < pages; i++) {
                String page = list.getTag(i).getValue();
                longest = Math.max(longest, page == null ? 0 : CrasherChecks.pageLength(page));
            }
            String t = tag.getStringTagValueOrNull("title");
            title = t == null ? 0 : t.length();
        } catch (RuntimeException e) {
            // The client writes books with the server's own serializer, so a legit edit always reads. The server's
            // reader is not stricter everywhere (one more level of NBT nesting than PacketEvents), so an edit that does
            // not read here could still reach it unjudged: it fails.
            return crasher.onUnreadableBook(player);
        }
        return crasher.onBook(player, pages, longest, title);
    }
}
