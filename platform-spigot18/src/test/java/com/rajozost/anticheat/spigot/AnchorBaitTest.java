package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What AnchorAuraB's look-alikes do that CrystalAuraB's do not ({@link CrystalBaitTest}). */
class AnchorBaitTest {

    private static final int GLOWSTONE = ConnectionEvents.ITEM_GLOWSTONE;
    private static final int TOTEM = 449;
    private static final int SLOT = 4;
    private static final int OTHER = 6;
    private static final long TICK = 50_000_000L;

    /** A client with 32 and 5 glowstone and something else in its hand. */
    private static final class Client implements PlayerContext.HotbarItemsListener {
        final ModernWire wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 1, v -> { });
        final AnchorBait bait = wire.session.check(AnchorBait.class);
        final List<Integer> told = new ArrayList<>();
        final Map<Integer, ItemStack> own = new TreeMap<>();
        long now = 1_000_000_000L;
        short transaction = -1;

        Client(long ping) {
            wire.engine.copyable = new int[41];
            wire.engine.copyable[SLOT] = 32;
            wire.engine.copyable[OTHER] = 5;
            wire.engine.mainHand = GLOWSTONE;
            wire.session.setHeldSlot(0);
            wire.session.context().addListeners(this);
            ModernWire.Api.own = packet -> {
                WrapperPlayServerSetPlayerInventory set = (WrapperPlayServerSetPlayerInventory) packet;
                own.put(set.getSlot(), set.getStack());
            };
            for (int i = 0; i < 40; i++) {
                transaction(ping);
            }
            assertNull(written(SLOT, 32));
        }

        @Override
        public void onHotbarItems(PlayerContext player, int flags, long nanos) {
            told.add(flags);
        }

        void transaction(long ping) {
            wire.session.sink().serverTransaction(now, 0, transaction, false);
            now += ping;
            wire.session.sink().clientTransaction(now, 0, transaction--, true);
        }

        /** The server writes a slot of the hotbar; null: as it is. */
        ItemStack written(int slot, int amount) {
            now += TICK;
            return wire.rewritten(new WrapperPlayServerSetPlayerInventory(slot,
                    ItemStack.builder().type(ItemTypes.GLOWSTONE).amount(amount).build()), now);
        }

        int last() {
            return told.get(told.size() - 1);
        }

        void deal(boolean fake) {
            wire.session.setHeldSlot(0);
            do {
                assertTrue(bait.deal(false));
            } while (((last() & ConnectionEvents.HOTBAR_LOOKALIKE) != 0) != fake);
            for (ItemStack item : own.values()) {
                assertEquals(fake ? ItemTypes.ITEM_FRAME : ItemTypes.GLOWSTONE, item.getType());
            }
            own.clear();
        }

        void click(int number, int slot, int item) {
            ConnectionEvents sink = wire.session.sink();
            wire.session.setHeldSlot(slot);
            sink.traceUsedItem(now, item, 0);
            sink.clientBlockSequence(now, number);
            sink.clientBlockPlace(now, 1);
            sink.placeTarget(now, 2, 64, 0, 8, 8, 8);
        }

        void carriedOut(int number) {
            now += TICK;
            wire.send(new WrapperPlayServerAcknowledgeBlockChanges(number), now);
        }

        void assertReal(int slot, int amount) {
            assertEquals(ItemTypes.GLOWSTONE, own.get(slot).getType());
            assertFalse(own.get(slot).hasComponentPatches());
            assertEquals(amount, own.get(slot).getAmount());
        }
    }

    @AfterEach
    void nobodyListens() {
        ModernWire.Api.own = packet -> { };
    }

    /** Whichever it had: after the first one nothing tells the two apart any more. */
    @Test
    void theRealOneComesBackWithTheFirstClick() {
        for (boolean fake : new boolean[] {false, true}) {
            Client client = new Client(TICK);
            client.deal(fake);
            client.click(7, SLOT, GLOWSTONE);
            assertEquals(ConnectionEvents.HOTBAR_GLOWSTONE, client.last());
            assertEquals(2, client.own.size());
            client.assertReal(SLOT, 31);
            client.assertReal(OTHER, 5);
            client.own.clear();
            assertNull(client.written(SLOT, 31), "the server's own is left as it is");
            client.carriedOut(7);
            client.click(8, SLOT, GLOWSTONE);
            client.carriedOut(8);
            assertTrue(client.own.isEmpty());
        }
    }

    /** The client counts one down for a click that the server refuses, and the server says nothing about the slot. */
    @Test
    void aRefusedClickUsesNothingUp() {
        Client client = new Client(TICK);
        client.deal(true);
        client.click(7, SLOT, GLOWSTONE);
        client.own.clear();
        client.carriedOut(6);
        assertTrue(client.own.isEmpty(), "an earlier click");
        client.carriedOut(7);
        assertEquals(1, client.own.size());
        client.assertReal(SLOT, 32);
        client.own.clear();
        client.carriedOut(8);
        assertTrue(client.own.isEmpty(), "once");
    }

    /** Until the anchor is lit for the client, a click on it with a block may count one down that nobody has placed. */
    @Test
    void clicksOnADarkAnchorAreSetRight() {
        Client client = new Client(TICK);
        client.deal(false);
        client.click(7, SLOT, GLOWSTONE);
        client.click(8, 0, TOTEM);
        assertEquals(0, client.wire.engine.resent, "it lit the anchor itself");
        client.carriedOut(8);
        client.deal(true);
        client.click(9, SLOT, GLOWSTONE);
        client.click(10, 0, TOTEM);
        assertEquals(1, client.wire.engine.resent);
        client.carriedOut(8);
        client.transaction(TICK);
        client.click(11, 0, TOTEM);
        assertEquals(2, client.wire.engine.resent);
        client.carriedOut(9);
        client.click(12, 0, TOTEM);
        assertEquals(3, client.wire.engine.resent, "the answer is under way");
        client.transaction(TICK);
        client.click(13, 0, TOTEM);
        assertEquals(3, client.wire.engine.resent);
    }

    @Test
    void aNewWorldCountsFromTheStart() {
        Client client = new Client(TICK);
        client.deal(true);
        client.click(9, SLOT, GLOWSTONE);
        client.click(1, 0, TOTEM);
        assertEquals(0, client.wire.engine.resent);
    }

    /** At 260 ms it is dealt; with more than 300 ms its anchors would stay dark for too long. */
    @Test
    void notWithASlowConnection() {
        assertTrue(new Client(260_000_000L).bait.deal(true));
        Client slow = new Client(330_000_000L);
        assertFalse(slow.bait.deal(true));
        for (int i = 0; i < 400; i++) {
            slow.transaction(TICK);
        }
        assertTrue(slow.bait.deal(true));
    }
}
