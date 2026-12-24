package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoundTripSecondsTest {

    private static final long MS = 1_000_000L;

    private final RoundTripSeconds trips = new RoundTripSeconds();

    /** Twenty answers a second, {@code from} to {@code to} seconds, each {@code rtt} ms. */
    private void answers(double from, double to, double rtt) {
        for (double t = from; t < to - 1E-9; t += 0.05D) {
            trips.add((long) (rtt * MS), at(t));
        }
    }

    private static long at(double seconds) {
        return Math.round(seconds * 1_000D) * MS;
    }

    private boolean stepped(double seconds, boolean steady) {
        return trips.stepped(at(seconds), trips.floorNanos(at(seconds)), steady);
    }

    @Test
    void theFloorIsTheFastestOfThirtySeconds() {
        assertEquals(-1L, trips.floorNanos(at(1)));
        answers(1, 2, 20);
        answers(2, 31, 90);
        assertEquals(20 * MS, trips.floorNanos(at(30.9)));
        answers(31, 40, 90);
        assertEquals(90 * MS, trips.floorNanos(at(31.1)));
        assertEquals(-1L, trips.floorNanos(at(90)));
    }

    @Test
    void theSpreadIsTheAverageAboveTheFloor() {
        answers(1, 2, 20);
        answers(2, 3, 40);
        assertEquals(10 * MS, trips.floorSpreadNanos(at(2.96), 20 * MS));
        assertEquals(0L, trips.floorSpreadNanos(at(90), 20 * MS));
    }

    @Test
    void aStepIsSeenAfterThreeWholeSeconds() {
        answers(0, 10, 20);
        answers(10, 20, 170);
        assertFalse(stepped(12.99, true));
        assertTrue(stepped(13, true));
        assertTrue(stepped(19.9, false));
    }

    @Test
    void aMomentOnTimeNowAndThenHidesNoStep() {
        answers(0, 10, 20);
        for (double t = 10; t < 30; t += 3) {
            answers(t, t + 2.9, 220);
            answers(t + 2.9, t + 3, 20);
        }
        assertTrue(stepped(25, true));
    }

    @Test
    void oneLongPauseIsNoStep() {
        answers(0, 10, 20);
        // Nothing for 2.5 s, then everything at once.
        for (double t = 10; t < 12.5; t += 0.05D) {
            trips.add((long) ((12.5 - t) * 1_000 + 20) * MS, at(12.52));
        }
        answers(12.6, 16, 20);
        for (double t = 12.6; t < 16; t += 0.1) {
            assertFalse(stepped(t, false), "at " + t);
        }
    }

    @Test
    void aPingThatClimbsIsNoStep() {
        answers(0, 10, 20);
        for (double t = 10; t < 25; t += 0.05D) {
            trips.add((long) (20 + (t - 10) * 13) * MS, at(t));
            assertFalse(stepped(t, false), "at " + t);
        }
    }

    @Test
    void onASlowLineTheLateAnswersMustBeEquallyLate() {
        Random random = new Random(5);
        answers(0, 10, 160);
        for (double t = 10; t < 20; t += 0.05D) {
            trips.add((long) (240 + random.nextInt(200)) * MS, at(t));
        }
        assertFalse(stepped(19, true));
        assertTrue(stepped(19, false));
    }
}
