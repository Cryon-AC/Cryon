package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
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
        public void serverChestSlots(long nanos, int slots) {
            seen.add("chest " + slots);
        }

        @Override
        public void serverOpenWindow(long nanos, int windowId) {
            seen.add("open " + windowId);
        }

        @Override
        public void clientClickedItem(long nanos, int itemId) {
            seen.add("clicked " + itemId);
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
        windows.click(click, 767, sink, 1L);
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
            assertEquals(slot[0] < 9 || slot[0] == 40 ? 2 : 1, seen.size());
        }
        seen.clear();
        windows.windowItems(bytes(0xC8, 0x01, 5, 0), sink, 1L);
        windows.click(bytes(0xC8, 0x01, 5, 0, 40, 0, 0), Protocols.V1_21_2, sink, 1L);
        assertEquals(Arrays.asList("items 200", "click 200 40 0 0"), seen);
    }

    /** Two slots changed: the clicked one is empty now, the other holds what was in it. */
    @Test
    void aShiftClickNamesWhatItMoved() {
        int[] versions = {Protocols.V1_20_5, Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_11, Protocols.V26_4};
        for (int protocol : versions) {
            boolean hashed = protocol >= Protocols.V1_21_5;
            for (ItemType type : new ItemType[]{ItemTypes.DIAMOND_SWORD, ItemTypes.NETHERITE_SWORD}) {
                int id = type.getId(ClientVersion.getById(protocol));
                ByteBuf buf = bytes(7, 5, 0, 12, 0, 1, 2, 0, 12, 0, 0, 40, hashed ? 1 : 3, id & 0x7F | 0x80, id >> 7);
                seen.clear();
                new ModernWindows(protocol).click(buf, protocol, sink, 1L);
                assertEquals(0, buf.readerIndex());
                int named = type == ItemTypes.DIAMOND_SWORD ? 276 : id << 16;
                assertEquals(Arrays.asList("clicked " + named, "click 7 12 0 1"), seen, Protocols.name(protocol));
            }
            seen.clear();
            new ModernWindows(protocol).click(bytes(7, 5, 0, 12, 0, 1, 0, 0), protocol, sink, 1L);
            assertEquals(Arrays.asList("clicked -1", "click 7 12 0 1"), seen);
            // ViaVersion says that the click of a client up to 1.16.5 changed nothing.
            seen.clear();
            new ModernWindows(protocol).click(bytes(7, 5, 0, 12, 0, 1, 0, 0), Protocols.V1_17 - 1, sink, 1L);
            assertEquals(Arrays.asList("click 7 12 0 1"), seen);
        }
    }

    @Test
    void chestsTellTheirSize() {
        for (int[] menu : new int[][]{{0, 9}, {2, 27}, {5, 54}, {6, 0}, {19, 0}, {20, 27}}) {
            assertOpens(new ModernWindows(Protocols.V1_21_11), menu[0], menu[1]);
        }
        assertOpens(new ModernWindows(Protocols.V26_4), 20, 0); // the merchant, one after 26.3's
        assertOpens(new ModernWindows(Protocols.V26_4), 21, 27);
    }

    private void assertOpens(ModernWindows windows, int menu, int slots) {
        seen.clear();
        ByteBuf buf = bytes(0xC8, 0x01, menu, 8, 0, 0);
        windows.open(buf, sink, 1L);
        assertEquals(0, buf.readerIndex());
        assertEquals(slots == 0 ? Arrays.asList("open 200") : Arrays.asList("chest " + slots, "open 200"), seen);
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
