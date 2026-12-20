package com.rajozost.anticheat.replay.grim;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Grim reference model on hand-written packet streams: each ported rule fires exactly where Grim's would. */
class GrimReferenceTest {

    private static final long TICK = 50_000_000L;

    /**
     * A still player, one transaction per server tick answered {@code pingTicks} later, flying packets every
     * {@code tickNanos}; a target standing {@code distance} blocks away along +z, attacked every second.
     */
    private static GrimReference run(long tickNanos, int pingTicks, double distance, int seconds) {
        GrimReference g = new GrimReference(true);
        g.serverJoinGame(0, 1);
        long serverTick = 0;
        long clientTime = 0;
        short id = -1;
        java.util.ArrayDeque<long[]> pending = new java.util.ArrayDeque<>();
        g.serverTransaction(0, 0, id, false);
        pending.add(new long[]{id--, (long) pingTicks * TICK});
        g.serverSpawnPlayer(1, 2, 0, 64 * 32, (int) Math.round(distance * 32));
        long end = seconds * 1_000_000_000L;
        int frame = 0;
        while (serverTick < end || clientTime < end) {
            if (serverTick <= clientTime) {
                serverTick += TICK;
                g.serverTransaction(serverTick, 0, id, false);
                pending.add(new long[]{id--, serverTick + (long) pingTicks * TICK});
                continue;
            }
            clientTime += tickNanos;
            while (!pending.isEmpty() && pending.peekFirst()[1] <= clientTime) {
                g.clientTransaction(clientTime, 0, (short) pending.pollFirst()[0], true);
            }
            if (++frame % 20 == 0) {
                g.clientAttack(clientTime, 2);
            }
            g.clientFlying(clientTime, true, 0.0, 64, 0.0, true, 0.0F, 0.0F, true);
        }
        return g;
    }

    @Test
    void steadyClientIsClean() {
        GrimReference g = run(TICK, 2, 2.5, 30);
        assertTrue(g.flags.isEmpty(), g.counts.toString());
    }

    @Test
    void fastClockFlagsTimer() {
        GrimReference g = run(TICK * 100 / 110, 2, 2.5, 30);
        assertTrue(g.counts.getOrDefault("Timer", 0) > 20, g.counts.toString());
        assertEquals(0, g.counts.getOrDefault("Reach", 0));
    }

    @Test
    void slowClockFlagsOnlyExperimentalNegativeTimer() {
        GrimReference g = run(TICK * 100 / 70, 2, 2.5, 30);
        assertTrue(g.counts.getOrDefault("NegativeTimer", 0) > 0, g.counts.toString());
        assertEquals(0, g.counts.getOrDefault("Timer", 0));
    }

    @Test
    void reachBeyondThreeFlagsAndAlertsAtOnce() {
        // The eye looks along +z at the target's face: distance - 0.3 (half width) - 0.1005 (border + threshold).
        GrimReference g = run(TICK, 2, 3.6, 10);
        assertTrue(g.counts.getOrDefault("Reach", 0) > 0, g.counts.toString());
        assertTrue(g.alertingChecks().containsKey("Reach"));
        GrimReference legit = run(TICK, 2, 3.35, 10);
        assertEquals(0, legit.counts.getOrDefault("Reach", 0), legit.counts.toString());
    }

    @Test
    void skippedTransactionFlagsTransactionOrder() {
        GrimReference g = new GrimReference();
        for (int i = 1; i <= 3; i++) {
            g.serverTransaction(i, 0, (short) -i, false);
        }
        g.clientTransaction(6_000_000_000L, 0, (short) -3, true);
        assertEquals(1, g.counts.getOrDefault("TransactionOrder", 0));
        g.clientKeepAlive(6_050_000_000L, 41); // an answer to a keep-alive from before the trace: Grim knew it
        assertEquals(0, g.counts.getOrDefault("BadPacketsO", 0));
        g.serverKeepAlive(6_060_000_000L, 7);
        g.clientKeepAlive(6_070_000_000L, 7);
        g.clientKeepAlive(6_100_000_000L, 42);
        assertEquals(1, g.counts.getOrDefault("BadPacketsO", 0));
    }
}
