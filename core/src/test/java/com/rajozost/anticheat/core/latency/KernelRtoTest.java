package com.rajozost.anticheat.core.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class KernelRtoTest {

    private static final long MS = 1_000_000L;

    @Test
    void boundIsAboveTheRealRoundTrip() {
        // srtt 0.5 ms (LAN) .. 400 ms, rttvar at its 200 ms floor or above: the bound is never below srtt and at most
        // 10 ms over it while the variance is at its floor.
        for (long srttUs = 500; srttUs <= 400_000; srttUs += 137) {
            for (long rttvarUs : new long[]{200_000, 260_000, 900_000}) {
                long rtoUs = srttUs + rttvarUs;
                long jiffies = (rtoUs + 3_999) / 4_000; // HZ 250, usecs_to_jiffies rounds up
                long ticks = jiffies * 100 / 250; // jiffies_to_clock_t rounds down
                long bound = KernelRto.srttUpperNanos(ticks, KernelRto.DEFAULT_RTO_MIN_NANOS);
                assertTrue(bound >= srttUs * 1_000L, "srtt " + srttUs + " bound " + bound);
                if (rttvarUs == 200_000) {
                    assertTrue(bound <= srttUs * 1_000L + 14 * MS, "srtt " + srttUs + " bound " + bound);
                }
            }
        }
    }

    @Test
    void columnBelowTheMinimumProvesALowerMinimum() {
        assertEquals(KernelRto.LOWER_MIN, KernelRto.srttUpperNanos(15, KernelRto.DEFAULT_RTO_MIN_NANOS));
        assertEquals(10 * MS, KernelRto.srttUpperNanos(20, KernelRto.DEFAULT_RTO_MIN_NANOS));
        assertEquals(60 * MS, KernelRto.srttUpperNanos(10, 50 * MS));
    }

    @Test
    void readsTheProcRow() {
        String row = "   3: 0500000A:63DD 04030201:C822 01 00000000:00000000 02:0000001A 00000000  1000        0 "
                + "123456 2 00000000854aa8ea 21 4 30 10 -1";
        assertEquals(21, KernelRto.rtoTicks(row.trim().split("\\s+")));
        assertEquals(KernelRto.UNKNOWN, KernelRto.rtoTicks("0: a b 01".split("\\s+")));
        assertEquals(KernelRto.DEFAULT_RTO_MIN_NANOS, KernelRto.rtoMinNanos(null));
        assertEquals(5 * MS, KernelRto.rtoMinNanos("5000\n"));
    }
}
