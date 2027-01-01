package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Long sessions: transaction ids wrap around, keep-alive ids are arbitrary longs, queues stay bounded. */
class LatencyTrackerWrapTest {

    private static final long TICK = 50_000_000L;

    /** The platform's own id sequence ({@code Session.nextTransaction}): -1 .. -32767, then again. */
    private static short id(int counter) {
        int n = counter & 0x7FFFFFFF;
        return (short) -(1 + n % 32767);
    }

    @Test
    void idsWrapManyTimesWithoutAnomalies() {
        LatencyTracker tracker = new LatencyTracker();
        Random random = new Random(7);
        ArrayDeque<Short> inFlight = new ArrayDeque<>();
        long now = 0L;
        int total = 3 * 32767 + 500;
        for (int c = 0; c < total; c++) {
            now += TICK;
            short id = id(c);
            assertTrue(LatencyTracker.isOwnTransaction(0, id, false));
            assertEquals(c + 1L, tracker.onTransactionSent(id, now));
            inFlight.add(id);
            // 0-6 ticks of latency, answered in order like a vanilla client.
            while (inFlight.size() > random.nextInt(7)) {
                assertEquals(0, tracker.onTransactionAck(inFlight.poll(), now + random.nextInt(1_000_000)));
            }
        }
        while (!inFlight.isEmpty()) {
            assertEquals(0, tracker.onTransactionAck(inFlight.poll(), now));
        }
        assertEquals(0L, tracker.anomalyCount());
        assertFalse(tracker.hasOverflowed());
        assertEquals(total, tracker.ackedSequence());
        assertEquals(0, tracker.pendingCount());
    }

    @Test
    void counterOverflowStaysNegativeAndNonZero() {
        // The platform's int counter overflows after 2^31 transactions (~3.4 years at 20/s): ids stay own ids.
        for (int c : new int[]{Integer.MAX_VALUE - 1, Integer.MAX_VALUE, Integer.MIN_VALUE, -1, 0}) {
            short id = id(c);
            assertTrue(id < 0 && id >= -32767, c + " -> " + id);
        }
    }

    @Test
    void longSilenceOverflowsAndRecovers() {
        LatencyTracker tracker = new LatencyTracker();
        long now = 0L;
        ArrayDeque<Short> inFlight = new ArrayDeque<>();
        // The client answers nothing for 1,100 ticks (55 s): the oldest are dropped, timing is marked unreliable.
        for (int c = 0; c < 1100; c++) {
            now += TICK;
            tracker.onTransactionSent(id(c), now);
            inFlight.add(id(c));
        }
        assertTrue(tracker.hasOverflowed());
        assertEquals(1024, tracker.pendingCount(), "bounded");
        // Then it answers everything in order: the dropped ones are unknown, the kept ones clear the overflow.
        int unknown = 0;
        while (!inFlight.isEmpty()) {
            if (tracker.onTransactionAck(inFlight.poll(), now) == LatencyTracker.UNKNOWN_ANSWER) {
                unknown++;
            }
        }
        assertEquals(0, tracker.pendingCount());
        assertFalse(tracker.hasOverflowed(), "every kept transaction answered: sequences hold again");
        assertEquals(1100L, tracker.ackedSequence());
        assertEquals(0, unknown, "answers before the first match are not judged");
    }

    /** The server never stops asking, so above one tick of ping something is always pending. */
    @Test
    void overflowClearsWhileTransactionsKeepComing() {
        LatencyTracker tracker = new LatencyTracker();
        long now = 0L;
        ArrayDeque<Short> inFlight = new ArrayDeque<>();
        int c = 0;
        for (; c < 1100; c++) {
            tracker.onTransactionSent(id(c), now += TICK);
            inFlight.add(id(c));
        }
        // The next one is written before the first answer is read, and drops one more.
        long lastKept = tracker.sentSequence() + 1L;
        // The client is back, 3 ticks behind: it answers all but the newest 3, every tick.
        for (int end = c + 200; c < end; c++) {
            tracker.onTransactionSent(id(c), now += TICK);
            inFlight.add(id(c));
            while (inFlight.size() > 3) {
                tracker.onTransactionAck(inFlight.poll(), now);
                assertEquals(tracker.ackedSequence() < lastKept, tracker.hasOverflowed(),
                        "at " + tracker.ackedSequence());
            }
            assertTrue(tracker.pendingCount() > 0);
        }
        assertFalse(tracker.hasOverflowed());
        // Another silence sets it again.
        for (int end = c + 1100; c < end; c++) {
            tracker.onTransactionSent(id(c), now += TICK);
        }
        assertTrue(tracker.hasOverflowed());
    }

    @Test
    void keepAliveIdsMatchAnyLongAndStayBounded() {
        LatencyTracker tracker = new LatencyTracker();
        long[] ids = {Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE};
        long now = 0L;
        for (long id : ids) {
            tracker.keepAlives().onSent(id, now += TICK);
        }
        assertEquals(TICK, tracker.keepAlives().onAnswer(Long.MIN_VALUE, now - 2 * TICK));
        assertEquals(0L, tracker.keepAlives().onAnswer(Long.MAX_VALUE, now), "ahead of older ones");
        assertTrue(tracker.keepAlives().idsReliable());
        assertEquals(TICK * 2, tracker.keepAlives().onAnswer(-1L, now), "passed over, but sent");
        assertTrue(tracker.keepAlives().onAnswer(-1L, now) < 0, "answered twice: unknown");
        assertTrue(tracker.keepAlives().onAnswer(Long.MAX_VALUE, now) < 0, "answered twice: unknown");

        // Far more unanswered keep-alives than the ring holds: the oldest are forgotten, ids are no longer trusted.
        for (int i = 0; i < 10_000; i++) {
            tracker.keepAlives().onSent(i, now += TICK);
        }
        assertFalse(tracker.keepAlives().idsReliable());
        assertTrue(tracker.keepAlives().onAnswer(0L, now) < 0, "the oldest was dropped");
        assertEquals(TICK, tracker.keepAlives().onAnswer(9_999L, now + TICK));
        for (int i = 9_936; i < 9_999; i++) {
            assertFalse(tracker.keepAlives().idsReliable(), "the forgotten ones may still come before " + i);
            assertTrue(tracker.keepAlives().onAnswer(i, now + TICK) > 0);
        }
        assertTrue(tracker.keepAlives().idsReliable(), "all that were sent after the forgotten ones are answered");
    }
}
