package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.self.SureUse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;


/** The stack in the client's hand while the packet that changes it (S2F, S30, S09, S06) is on its way. */
class HandOnItsWayTest {

    private static final int HOTBAR = 36;
    private static final int SWORD = 276;
    private static final int APPLE = 322;

    private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "t");
    private final List<String> events = new ArrayList<>();
    private int sent;
    private int answered;
    private long now;

    HandOnItsWayTest() {
        ctx.addListeners(new PlayerContext.ItemUseListener() {
            @Override
            public void onItemUse(PlayerContext player, int kind) {
                events.add("use");
            }

            @Override
            public void onItemUseEnd(PlayerContext player, boolean fromServer) {
                events.add(fromServer ? "server-end" : "client-end");
            }

            @Override
            public void onItemUseMayEnd(PlayerContext player) {
                events.add("may-end");
            }

            @Override
            public void onItemUseMayGoOn(PlayerContext player) {
                events.add("may-go-on");
            }

            @Override
            public void onServerSlot(PlayerContext player) {
                events.add("server-slot");
            }
        });
        ctx.serverJoinGame(now, 1);
    }

    private void transaction() {
        ctx.serverTransaction(++now, 0, (short) -++sent, false);
    }

    private void answerAll() {
        while (answered < sent) {
            ctx.clientTransaction(++now, 0, (short) -++answered, true);
        }
    }

    private void tick() {
        ctx.clientFlying(++now, true, 0.5D, 64.0D, 0.5D, true, 0.0F, 0.0F, true);
    }

    /** The client holds {@code slot}, by its own report. */
    private void held(int slot) {
        transaction();
        ctx.serverHeldItemChange(++now, slot);
        transaction();
        answerAll();
        ctx.clientHeldItemChange(++now, slot);
        tick();
        tick();
        events.clear();
        assertFalse(ctx.hand().handMayDiffer());
        assertFalse(ctx.hand().handItemMayDiffer());
    }

    @Test
    void aDropIsAnsweredAfterTheNextTransaction() {
        held(0);
        ctx.clientDigging(++now, ConnectionEvents.DIG_DROP_ITEM);
        assertTrue(ctx.hand().handMayDiffer());
        transaction();
        answerAll();
        assertTrue(ctx.hand().handMayDiffer());
        transaction();
        answerAll();
        assertFalse(ctx.hand().handMayDiffer());
    }

    @Test
    void theSlotInHandSetAgainEndsNoUse() {
        held(2);
        ctx.serverHeldItemChange(++now, 2);
        assertEquals(Arrays.asList("server-slot"), events);
        // A switch of the client's own before it is never reported: another item until it has arrived.
        assertTrue(ctx.hand().handItemMayDiffer());
        transaction();
        answerAll();
        assertFalse(ctx.hand().handItemMayDiffer());
        events.clear();
        ctx.serverHeldItemChange(++now, 3);
        assertEquals(Arrays.asList("server-end", "server-slot"), events);
    }

    @Test
    void aSlotOfAnotherWindowMayBeTheOneInHand() {
        held(0);
        ctx.serverSetSlot(++now, 0, HOTBAR + 1);
        assertEquals(new ArrayList<String>(), events);
        ctx.serverSetSlot(++now, 5, 40);
        assertEquals(Arrays.asList("may-end"), events);
        ctx.serverSetSlot(++now, 0, HOTBAR);
        assertEquals(Arrays.asList("may-end", "server-end"), events);
    }

    @Test
    void aSlotOnItsWayWhenTheClientSwitchesToIt() {
        held(0);
        transaction();
        ctx.serverSetSlot(++now, 0, HOTBAR + 4);
        assertEquals(Long.MAX_VALUE, ctx.hand().handChangeSeq());
        transaction();
        ctx.clientHeldItemChange(++now, 4);
        // Written after the first of the two: the client may have it from that one's answer on.
        assertEquals(sent - 1, ctx.hand().handChangeSeq() - ctx.latency().ackedSequence() + answered);
        assertTrue(ctx.hand().handMayDiffer());
        answerAll();
        assertEquals(Long.MAX_VALUE, ctx.hand().handChangeSeq());
        assertFalse(ctx.hand().handMayDiffer());
    }

    /** A sword worn every few ticks over a slow line: always one on its way, and each with its own answer. */
    @Test
    void severalOnTheirWayAreEachTheirOwn() {
        held(0);
        transaction();
        ctx.serverSetSlot(++now, 0, HOTBAR);
        transaction();
        transaction();
        ctx.serverSetSlot(++now, 0, HOTBAR);
        transaction();
        long first = ctx.hand().handChangeSeq();
        ctx.clientTransaction(++now, 0, (short) -++answered, true);
        assertEquals(first, ctx.hand().handChangeSeq());
        ctx.clientTransaction(++now, 0, (short) -++answered, true);
        assertEquals(first + 2, ctx.hand().handChangeSeq());
        answerAll();
        assertEquals(Long.MAX_VALUE, ctx.hand().handChangeSeq());
        transaction();
        for (int i = 0; i < 40; i++) {
            ctx.serverSetSlot(++now, 0, HOTBAR);
        }
        assertEquals(ctx.latency().ackedSequence(), ctx.hand().handChangeSeq());
    }

    @Test
    void aSwitchTakenBackWithinATickLetsTheUseGoOn() {
        held(1);
        ctx.serverHeldItemChange(++now, 6);
        transaction();
        answerAll();
        events.clear();
        // The S09's slot and the key back, a tick apart: the stack in use never left the hand when a tick looked.
        ctx.clientHeldItemChange(++now, 6);
        tick();
        ctx.clientHeldItemChange(++now, 1);
        assertTrue(events.contains("may-go-on"), events.toString());
    }

    /** The server sets the slot the client is just switching to: its report still ends the use (packet fuzzer, kits). */
    @Test
    void theClientsOwnSwitchBesideTheServersSameSlot() {
        held(1);
        transaction();
        ctx.serverHeldItemChange(++now, 6);
        events.clear();
        ctx.clientHeldItemChange(++now, 6);
        assertEquals(Arrays.asList("client-end"), events);
    }

    /** So does its first report since the join. */
    @Test
    void theClientsFirstSwitchBesideTheServersSameSlot() {
        ctx.serverHeldItemChange(++now, 0);
        transaction();
        answerAll();
        transaction();
        ctx.serverHeldItemChange(++now, 4);
        events.clear();
        ctx.clientHeldItemChange(++now, 4);
        assertEquals(Arrays.asList("client-end"), events);
    }

    @Test
    void aSwitchHeldForLongerDoesNot() {
        held(1);
        ctx.serverHeldItemChange(++now, 6);
        transaction();
        answerAll();
        events.clear();
        ctx.clientHeldItemChange(++now, 6);
        tick();
        tick();
        ctx.clientHeldItemChange(++now, 1);
        assertFalse(events.contains("may-go-on"), events.toString());
    }

    @Test
    void hungerOnItsWay() {
        ctx.serverHealth(++now, 20.0F, 20);
        transaction();
        answerAll();
        assertTrue(ctx.hand().mayBeFull());
        ctx.serverHealth(++now, 20.0F, 19);
        assertTrue(ctx.hand().mayBeFull());
        transaction();
        answerAll();
        assertFalse(ctx.hand().mayBeFull());
    }

    @Test
    void anotherItemOnItsWay() {
        held(0);
        ctx.serverSlotItem(++now, 0, HOTBAR, SWORD);
        ctx.serverSetSlot(now, 0, HOTBAR);
        transaction();
        answerAll();
        assertFalse(ctx.hand().handItemMayDiffer());
        // The same item again (its durability) is no other one; an apple is.
        ctx.serverSlotItem(++now, 0, HOTBAR, SWORD);
        ctx.serverSetSlot(now, 0, HOTBAR);
        assertFalse(ctx.hand().handItemMayDiffer());
        assertTrue(ctx.hand().handMayDiffer());
        ctx.serverSlotItem(++now, 0, HOTBAR, APPLE);
        ctx.serverSetSlot(now, 0, HOTBAR);
        assertTrue(ctx.hand().handItemMayDiffer());
        transaction();
        answerAll();
        assertFalse(ctx.hand().handItemMayDiffer());
    }

    private void gives(int item) {
        ctx.serverSlotItem(++now, 0, HOTBAR, item);
        ctx.serverSetSlot(now, 0, HOTBAR);
    }

    /** The client holds slot 0, empty for all sides. */
    private void emptyHand() {
        held(0);
        gives(ConnectionEvents.ITEM_EMPTY);
        transaction();
        answerAll();
    }

    private boolean blocks(SureUse use, int item) {
        ctx.clientUsedStack(++now, item << 16);
        use.start(ctx, ConnectionEvents.USE_BLOCK);
        return use.surely(ctx, ctx.latency().ackedSequence());
    }

    /** A {@code C08} with the sword just given: the client has the packet, though it answered nothing since. */
    @Test
    void theItemAUseNamesProvesItsSlotPacket() {
        emptyHand();
        SureUse use = new SureUse(0);
        ctx.addListeners(useEnds(use));
        gives(SWORD << 16);
        transaction();
        assertTrue(ctx.hand().handItemMayDiffer());
        assertTrue(blocks(use, SWORD));
        assertFalse(ctx.hand().handItemMayDiffer());
        transaction();
        answerAll();
        assertTrue(use.surely(ctx, ctx.latency().ackedSequence()));
        // The next packet for the slot ends that use as any other.
        gives(SWORD << 16);
        transaction();
        answerAll();
        assertFalse(use.surely(ctx, ctx.latency().ackedSequence()));
    }

    /** It eats, a sword came for the next slot before, and it switches there: the end of the meal is still on its way. */
    @Test
    void aMealsEndOnItsWayIsNotProvenByAnotherSlot() {
        window(ConnectionEvents.ITEM_EMPTY);
        held(1);
        ctx.serverSlotItem(++now, 0, HOTBAR, SWORD << 16);
        ctx.serverSetSlot(now, 0, HOTBAR);
        transaction();
        ctx.serverSlotItem(++now, 0, HOTBAR + 1, 364 << 16);
        ctx.serverSetSlot(now, 0, HOTBAR + 1);
        ctx.clientHeldItemChange(++now, 0);
        ctx.clientUsedStack(++now, SWORD << 16);
        assertFalse(ctx.hand().handProven());
    }

    /** A kit: every slot anew, or slot by slot. The other slots' packets say nothing of the one in hand. */
    @Test
    void theItemAUseNamesProvesAKit() {
        Runnable[] kits = {
                () -> { gives(SWORD << 16); ctx.serverSlotItem(++now, 0, HOTBAR + 1, 261 << 16);
                    ctx.serverSetSlot(now, 0, HOTBAR + 1); },
                () -> window(SWORD << 16)};
        for (Runnable kit : kits) {
            window(ConnectionEvents.ITEM_EMPTY);
            held(0);
            kit.run();
            transaction();
            ctx.clientUsedStack(++now, SWORD << 16);
            assertTrue(ctx.hand().handProven());
            // Of the bow it only knows more once it uses it.
            ctx.clientHeldItemChange(++now, 1);
            assertFalse(ctx.hand().handProven());
            transaction();
            answerAll();
        }
    }

    private void window(int first) {
        for (int h = 0; h < 9; h++) {
            ctx.serverSlotItem(++now, 0, HOTBAR + h, h == 0 ? first : ConnectionEvents.ITEM_EMPTY);
        }
        ctx.serverWindowItems(now, 0);
    }

    /** Each of these leaves another way the client may have come by the item it names. */
    @Test
    void anItemTheClientMayHaveOtherwiseProvesNothing() {
        Runnable[] ways = {
                // The same sword with more wear.
                () -> { gives(SWORD << 16); transaction(); answerAll(); gives(SWORD << 16); },
                // The client may still hold the one before the last change.
                () -> { gives(SWORD << 16); transaction(); answerAll(); gives(APPLE << 16); gives(SWORD << 16); },
                // A packet behind it.
                () -> { gives(SWORD << 16); gives(SWORD << 16); },
                () -> { gives(SWORD << 16); ctx.serverHeldItemChange(++now, 0); },
                () -> { gives(SWORD << 16); ctx.serverWindowItems(++now, 0); },
                // Its own clicks move stacks.
                () -> { gives(SWORD << 16); ctx.clientWindowClick(++now, 0, HOTBAR, 0, 0); },
                () -> { ctx.clientWindowClick(++now, 0, HOTBAR, 0, 0); gives(SWORD << 16); },
                // Another slot in hand.
                () -> { gives(SWORD << 16); ctx.clientHeldItemChange(++now, 1); }};
        for (int i = 0; i < ways.length; i++) {
            emptyHand();
            ways[i].run();
            transaction();
            ctx.clientUsedStack(++now, SWORD << 16);
            assertFalse(ctx.hand().handProven(), "way " + i);
            transaction();
            answerAll();
        }
        emptyHand();
        gives(APPLE << 16);
        transaction();
        ctx.clientUsedStack(++now, APPLE << 16);
        assertFalse(ctx.hand().handProven(), "an item it may make itself");
        ctx.serverGameMode(++now, 1);
        transaction();
        answerAll();
        gives(ConnectionEvents.ITEM_EMPTY);
        transaction();
        answerAll();
        gives(SWORD << 16);
        transaction();
        ctx.clientUsedStack(++now, SWORD << 16);
        assertFalse(ctx.hand().handProven(), "creative");
    }

    private static PlayerContext.ItemUseListener useEnds(SureUse use) {
        return new PlayerContext.ItemUseListener() {
            @Override
            public void onItemUse(PlayerContext player, int kind) {
            }

            @Override
            public void onItemUseEnd(PlayerContext player, boolean fromServer) {
                use.end(player, fromServer);
            }
        };
    }

    private void sword(boolean knockback) {
        if (knockback) {
            ctx.serverSlotKnockback(++now, HOTBAR);
        }
        ctx.serverSetSlot(now, 0, HOTBAR);
        transaction();
    }

    @Test
    void aKnockbackItemIsKnownFromTheAnswerOn() {
        held(0);
        assertFalse(ctx.hand().surelyKnockback());
        sword(true);
        assertFalse(ctx.hand().surelyKnockback());
        answerAll();
        assertTrue(ctx.hand().surelyKnockback());
        // The same sword with more wear leaves no gap, one without ends it as it is written.
        sword(true);
        assertTrue(ctx.hand().surelyKnockback());
        sword(false);
        assertFalse(ctx.hand().surelyKnockback());
        sword(true);
        assertFalse(ctx.hand().surelyKnockback());
        answerAll();
        assertTrue(ctx.hand().surelyKnockback());
        ctx.clientHeldItemChange(++now, 1);
        assertFalse(ctx.hand().surelyKnockback());
        ctx.clientHeldItemChange(++now, 0);
        assertTrue(ctx.hand().surelyKnockback());
    }

    /** The slot the server gave it is the client's once its {@code C09} says so: it reports it before it attacks. */
    @Test
    void theSlotOfAKnockbackItemIsTheLastOneReported() {
        held(0);
        sword(true);
        answerAll();
        ctx.serverHeldItemChange(++now, 1);
        transaction();
        assertTrue(ctx.hand().surelyKnockback());
        answerAll();
        ctx.clientHeldItemChange(++now, 1);
        assertFalse(ctx.hand().surelyKnockback());
    }

    /** A click, a drop, a respawn, another window: the client may have moved or lost the stack itself. */
    @Test
    void aKnockbackItemTheClientMayHaveMovedIsNotKnown() {
        Runnable[] moves = {() -> ctx.clientWindowClick(++now, 0, HOTBAR, 0, 0),
                () -> ctx.clientDigging(++now, ConnectionEvents.DIG_DROP_ITEM), () -> ctx.serverRespawn(++now),
                () -> ctx.serverSetSlot(++now, 5, 40), () -> ctx.serverWindowItems(++now, 5),
                () -> ctx.serverWindowItems(++now, 0)};
        for (Runnable move : moves) {
            held(0);
            sword(true);
            answerAll();
            assertTrue(ctx.hand().surelyKnockback());
            move.run();
            assertFalse(ctx.hand().surelyKnockback());
            transaction();
            answerAll();
            assertFalse(ctx.hand().surelyKnockback());
        }
        ctx.serverSlotKnockback(++now, HOTBAR);
        ctx.serverWindowItems(now, 0);
        transaction();
        answerAll();
        assertTrue(ctx.hand().surelyKnockback());
    }

    /**
     * The client's own switch was on its way when the server wrote its S09: the client reports the server's slot after
     * that switch, and its key takes it back in the same tick (physics oracle, stone with items, seed 161).
     */
    @Test
    void theEchoOfAServerSlotIsKnownBehindASwitchOnItsWay() {
        held(4);
        ctx.serverHeldItemChange(++now, 1);
        transaction();
        ctx.clientHeldItemChange(++now, 3);
        tick();
        answerAll();
        ctx.clientHeldItemChange(++now, 1);
        tick();
        events.clear();
        ctx.clientHeldItemChange(++now, 3);
        assertTrue(events.contains("may-go-on"), events.toString());
        tick();
        // The client's own switches, there and back, a tick apart: no use goes on through them.
        ctx.clientHeldItemChange(++now, 1);
        tick();
        events.clear();
        ctx.clientHeldItemChange(++now, 3);
        assertFalse(events.contains("may-go-on"), events.toString());
    }

    /**
     * The client's own switch to the very slot of the S09 was on its way: it is not the echo, which follows once the
     * client has the S09 (physics oracle, slime with items, seed 275).
     */
    @Test
    void theClientsOwnSwitchToTheServersSlotIsNoEcho() {
        held(4);
        transaction();
        ctx.serverHeldItemChange(++now, 2);
        transaction();
        ctx.clientHeldItemChange(++now, 2);
        tick();
        ctx.clientHeldItemChange(++now, 0);
        assertFalse(events.contains("may-go-on"), events.toString());
        tick();
        answerAll();
        ctx.clientHeldItemChange(++now, 2);
        tick();
        events.clear();
        ctx.clientHeldItemChange(++now, 0);
        assertTrue(events.contains("may-go-on"), events.toString());
    }

    /**
     * Two S09s, to another slot and back, may reach the client before one tick: the stack in use never left its hand
     * (physics oracle, Speed and Jump Boost with jitter and items, seed 301).
     */
    @Test
    void aUseMayGoOnThroughTwoServerSlotsThatCancelOut() {
        held(1);
        ctx.serverHeldItemChange(++now, 4);
        transaction();
        assertFalse(events.contains("may-go-on"), events.toString());
        ctx.serverHeldItemChange(++now, 1);
        assertTrue(events.contains("may-go-on"), events.toString());
        transaction();
        answerAll();
        tick();
        // The client had the first before the second was written: the use is over.
        events.clear();
        ctx.serverHeldItemChange(++now, 4);
        transaction();
        answerAll();
        tick();
        ctx.serverHeldItemChange(++now, 1);
        assertFalse(events.contains("may-go-on"), events.toString());
    }

    /**
     * The same two S09s, a tick apart at the client, whose key took the first one back in its tick: it reports that slot
     * after the server wrote the second one, and the use goes on (physics oracle, water with items, seed 11000).
     */
    @Test
    void theEchoOfAServerSlotIsKnownBehindTheNextServerSlot() {
        held(1);
        ctx.clientHeldItemChange(++now, 1);
        tick();
        ctx.serverHeldItemChange(++now, 3);
        transaction();
        ctx.serverHeldItemChange(++now, 1);
        transaction();
        ctx.clientTransaction(++now, 0, (short) -++answered, true);
        ctx.clientHeldItemChange(++now, 3);
        tick();
        events.clear();
        answerAll();
        ctx.clientHeldItemChange(++now, 1);
        assertTrue(events.contains("may-go-on"), events.toString());
        // Its own switches after both have arrived are no echo.
        tick();
        ctx.clientHeldItemChange(++now, 3);
        tick();
        events.clear();
        ctx.clientHeldItemChange(++now, 1);
        assertFalse(events.contains("may-go-on"), events.toString());
    }

    /**
     * A client that has reported no slot yet: the one its key goes back to after the echo of the S09 may be any, also
     * the one it eats from (physics oracle, mixed blocks with items, seed 22216).
     */
    @Test
    void theFirstReportMayGoBackToAnySlot() {
        ctx.serverHeldItemChange(++now, 1);
        transaction();
        answerAll();
        ctx.clientHeldItemChange(++now, 1);
        tick();
        events.clear();
        ctx.clientHeldItemChange(++now, 5);
        assertTrue(events.contains("may-go-on"), events.toString());
        // From then on its slot is known.
        tick();
        tick();
        ctx.serverHeldItemChange(++now, 2);
        transaction();
        answerAll();
        ctx.clientHeldItemChange(++now, 2);
        tick();
        events.clear();
        ctx.clientHeldItemChange(++now, 7);
        assertFalse(events.contains("may-go-on"), events.toString());
    }
}
