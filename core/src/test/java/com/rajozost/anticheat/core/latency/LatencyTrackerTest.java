package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LatencyTrackerTest {

    @Test
    void inOrderAnswersAdvanceSequenceAndMeasureRtt() {
        LatencyTracker t = new LatencyTracker();
        t.onTransactionSent((short) -1, 1_000);
        t.onTransactionSent((short) -2, 2_000);
        t.onTransactionAck((short) -1, 51_000);
        assertEquals(1, t.ackedSequence());
        assertEquals(50_000, t.lastRttNanos());
        assertEquals(1, t.pendingCount());
        assertEquals(0, t.anomalyCount());
    }

    @Test
    void answeredIsWhenTheLastAnsweredTransactionWasWritten() {
        LatencyTracker t = new LatencyTracker();
        t.onTransactionSent((short) -1, 1_000);
        t.onTransactionSent((short) -2, 51_000);
        assertEquals(70_000, t.answeredNanos(70_000), "none answered yet");
        t.onTransactionAck((short) -1, 81_000);
        assertEquals(1_000, t.answeredNanos(81_000));
        assertEquals(1_000, t.answeredNanos(91_000));
        t.onTransactionAck((short) -2, 101_000);
        assertEquals(51_000, t.answeredNanos(101_000));
    }

    @Test
    void skippedTransactionIsAnAnomaly() {
        LatencyTracker t = new LatencyTracker();
        t.onTransactionSent((short) -1, 0);
        t.onTransactionSent((short) -2, 0);
        t.onTransactionAck((short) -2, 10);
        assertEquals(1, t.anomalyCount());
        assertEquals(2, t.ackedSequence());
        t.onTransactionAck((short) -7, 10);
        assertEquals(2, t.anomalyCount());
    }

    @Test
    void floorSpreadIsTheFastestQuartersReach() {
        LatencyTracker t = new LatencyTracker();
        assertEquals(0, t.recentFloorSpreadNanos());
        // 64 round trips of 100 to 163, the slow ones first, after 64 older ones that no longer count.
        long now = 0;
        for (int i = 0; i < 128; i++) {
            now += 1000;
            t.onTransactionSent((short) (-1 - i), now);
            t.onTransactionAck((short) (-1 - i), now + (i < 64 ? 5 : 100 + 127 - i));
        }
        assertEquals(100, t.minRecentRttNanos());
        assertEquals(16, t.recentFloorSpreadNanos());
    }

    @Test
    void answersFromBeforeTrackingBeganAreNotAnomalies() {
        // A trace started mid-session: answers to transactions written before it arrive first.
        LatencyTracker t = new LatencyTracker();
        t.onTransactionAck((short) -40, 5);
        t.onTransactionSent((short) -43, 10);
        t.onTransactionAck((short) -41, 15);
        t.onTransactionAck((short) -42, 20);
        t.onTransactionAck((short) -43, 30);
        assertEquals(0, t.anomalyCount());
        assertEquals(1, t.ackedSequence());
        t.onTransactionAck((short) -44, 40); // after the first matched answer, unknown answers count again
        assertEquals(1, t.anomalyCount());
    }

    @Test
    void overflowClearsOnceTheKeptTransactionsAreAnswered() {
        LatencyTracker t = new LatencyTracker();
        long ms = 1_000_000L;
        for (int i = 0; i < 1100; i++) {
            t.onTransactionSent((short) -(i + 1), i * 50 * ms);
        }
        org.junit.jupiter.api.Assertions.assertTrue(t.hasOverflowed());
        // The 76 dropped ones are answered first (unknown now), then the 1024 kept ones in order.
        for (int i = 0; i < 1100; i++) {
            t.onTransactionAck((short) -(i + 1), 60_000 * ms + i * ms);
            if (i >= 76 && i < 1099) {
                org.junit.jupiter.api.Assertions.assertTrue(t.hasOverflowed(), "still pending at " + i);
            }
        }
        org.junit.jupiter.api.Assertions.assertFalse(t.hasOverflowed());
    }
}
