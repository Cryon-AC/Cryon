package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ModernWindowsTest {

    private final List<String> seen = new ArrayList<>();
    private final ConnectionEvents sink = new NoOpConnectionEvents() {
        @Override
        public void serverSlotItem(long nanos, int windowId, int slot, int item) {
            seen.add("item " + windowId + " " + slot + " " + item);
        }

        @Override
        public void serverSetSlot(long nanos, int windowId, int slot) {
            seen.add("slot " + windowId + " " + slot);
        }

        @Override
        public void serverWindowItems(long nanos, int windowId) {
            seen.add("items " + windowId);
        }

        @Override
        public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
            seen.add("click " + windowId + " " + slot + " " + button + " " + mode);
        }
    };

    @BeforeAll
    static void packetEvents() {
        PacketEventsForTests.install();
    }

    @Test
    void windowIdsAreBytesUpTo1211() {
        ModernWindows windows = new ModernWindows(767);
        // window 0, state 300, slot 37: 3 of item 936
        setSlot(windows, bytes(0, 0xAC, 0x02, 0, 37, 3, 0xA8, 0x07, 0, 0));
        // the cursor, empty
        setSlot(windows, bytes(-1, 5, 0xFF, 0xFF, 0));
        // -2: the inventory's own slot 8, emptied
        setSlot(windows, bytes(-2, 5, 0, 8, 0));
        ByteBuf click = bytes(200, 5, 0xFC, 0x19, 1, 4);
        windows.click(click, sink, 1L);
        assertEquals(0, click.readerIndex());
        assertEquals(Arrays.asList("item 0 37 " + (936 << 16), "slot 0 37", "slot -1 -1", "item 0 44 -1", "slot 0 44",
                "click 200 -999 1 4"), seen);
    }

    @Test
    void windowIdsAreVarIntsFrom1212() {
        ModernWindows windows = new ModernWindows(Protocols.V1_21_2);
        setSlot(windows, bytes(0xC8, 0x01, 5, 0, 40, 1, 1, 0, 0)); // window 200: its slot 40 is not the hotbar
        for (int[] slot : new int[][]{{0, 36}, {8, 44}, {9, 9}, {35, 35}, {36, 8}, {39, 5}, {40, 45}}) {
            seen.clear();
            windows.setPlayerInventory(bytes(slot[0], 0), sink, 1L);
            assertEquals("slot 0 " + slot[1], seen.get(seen.size() - 1));
            assertEquals(slot[0] < 9 ? 2 : 1, seen.size());
        }
        seen.clear();
        windows.windowItems(bytes(0xC8, 0x01, 5, 0), sink, 1L);
        windows.click(bytes(0xC8, 0x01, 5, 0, 40, 0, 1), sink, 1L);
        assertEquals(Arrays.asList("items 200", "click 200 40 0 1"), seen);
    }

    private void setSlot(ModernWindows windows, ByteBuf buf) {
        windows.setSlot(buf, sink, 1L);
        assertEquals(0, ByteBufHelper.readerIndex(buf));
    }

    private static ByteBuf bytes(int... values) {
        ByteBuf buf = Unpooled.buffer();
        for (int v : values) {
            buf.writeByte(v);
        }
        return buf;
    }
}
