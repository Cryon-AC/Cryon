package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.UnpooledByteBufAllocationHelper;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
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

    private BookPayloads() {
    }

    static boolean isBook(String channel) {
        return EDIT.equals(channel) || SIGN.equals(channel);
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
                longest = Math.max(longest, page == null ? 0 : page.length());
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
