package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ViewerActsTest {

    private final PlayerContext context = new PlayerContext(new UUID(1L, 2L), "Viewer");
    private final ViewerActs acts = new ViewerActs();

    ViewerActsTest() {
        context.addListeners(acts);
    }

    private void dig(int action, int x) {
        context.clientRawFields(1L, ConnectionEvents.RAW_DIG, action, x, 5, -7, 1);
    }

    @Test
    void theBlockItDigsIsOpenFromTheStartUntilItLetsGo() {
        assertEquals(ViewerActs.NONE, acts.dug(18.5D, 5.62D, -6.5D));
        dig(ConnectionEvents.DIG_START, 20);
        assertEquals(OpaqueBlocks.place(20, 5, -7), acts.dug(18.5D, 5.62D, -6.5D));
        dig(ConnectionEvents.DIG_FINISH, 20);
        assertEquals(OpaqueBlocks.place(20, 5, -7), acts.dug(18.5D, 5.62D, -6.5D), "the server takes it away later");
        dig(ConnectionEvents.DIG_ABORT, 20);
        assertEquals(ViewerActs.NONE, acts.dug(18.5D, 5.62D, -6.5D));
        dig(ConnectionEvents.DIG_START, 40);
        assertEquals(ViewerActs.NONE, acts.dug(18.5D, 5.62D, -6.5D), "no client digs that far away");
    }

    @Test
    void placesDiffer() {
        assertNotEquals(OpaqueBlocks.place(1, 2, 3), OpaqueBlocks.place(1, 3, 2));
        assertNotEquals(OpaqueBlocks.place(-1, -1, -1), OpaqueBlocks.place(-1, 255, -1));
        assertNotEquals(ViewerActs.NONE, OpaqueBlocks.place(-1, -1, -1));
    }

    @Test
    void aStrongPushCountsUntilItsMovesAreHere() {
        acts.onServerVelocity(context, 0.4D, 0.4D, -0.4D);
        assertFalse(acts.pushed(), "a hit");
        acts.onServerVelocity(context, 0.0D, 1.0D, 0.0D);
        assertTrue(acts.pushed());
        acts.onTransactionAck(context, context.latency().sentSequence(), 1L, 1L);
        assertTrue(acts.pushed(), "the transaction before it says nothing");
        acts.onTransactionAck(context, context.latency().sentSequence() + 1L, 1L, 1L);
        assertTrue(acts.pushed(), "its moves are on the way");
        long end = System.nanoTime() + 2_000_000_000L;
        while (acts.pushed() && System.nanoTime() < end) {
            Thread.yield();
        }
        assertFalse(acts.pushed());
        acts.onServerExplosion(context, 0.0D, 0.0D, -0.9D);
        assertTrue(acts.pushed());
    }
}
