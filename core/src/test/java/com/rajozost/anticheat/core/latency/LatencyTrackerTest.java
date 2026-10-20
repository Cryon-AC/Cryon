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
}
