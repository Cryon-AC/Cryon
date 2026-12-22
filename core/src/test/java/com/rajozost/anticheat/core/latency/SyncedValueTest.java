package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SyncedValueTest {

    private static double[] values(SyncedValue v) {
        double[] out = new double[SyncedValue.MAX_VALUES];
        return java.util.Arrays.copyOf(out, v.values(out));
    }

    @Test
    void holdsEveryValueTheClientMayUse() {
        SyncedValue v = new SyncedValue(3.0);
        assertArrayEquals(new double[]{3.0}, values(v));
        v.set(5.0, 10);
        v.set(2.0, 12);
        assertArrayEquals(new double[]{3.0, 5.0, 2.0}, values(v));
        assertEquals(5.0, v.high());
        // Answered 10: the packet after it may still be on its way. Answered 11: it came before that.
        v.onAcked(10);
        assertEquals(5.0, v.high());
        v.onAcked(11);
        assertArrayEquals(new double[]{5.0, 2.0}, values(v));
        v.onAcked(13);
        assertArrayEquals(new double[]{2.0}, values(v));
        assertEquals(2.0, v.latest());
    }

    /** A client that holds its answers keeps no older value than one that answers in time would. */
    @Test
    void countsAsProcessedWhatAnAnsweringClientHad() {
        SyncedValue v = new SyncedValue(5.0);
        v.set(3.0, 10);
        assertEquals(5.0, v.high());
        assertEquals(5.0, v.high(10));
        assertEquals(3.0, v.high(11));
        v.set(4.0, 20);
        assertEquals(4.0, v.high(11));
    }

    /** More changes than it holds: the oldest ones widen the applied range until the client answers. */
    @Test
    void foldsWhatItCannotHold() {
        SyncedValue v = new SyncedValue(3.0);
        v.set(9.0, 1);
        v.set(1.0, 2);
        for (int i = 0; i < SyncedValue.CAPACITY; i++) {
            v.set(4.0 + i * 0.1, 3 + i);
        }
        assertEquals(9.0, v.high());
        assertEquals(1.0, values(v)[0]);
        v.onAcked(4);
        assertEquals(4.0 + (SyncedValue.CAPACITY - 1) * 0.1, v.high());
    }
}
