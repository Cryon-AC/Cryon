package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MissedPacketsTest {

    private static final long SECOND = 1_000_000_000L;
    private static final long START = -5L * SECOND; // System.nanoTime() may be negative

    @Test
    void holdsBansForAMinuteAfterTheLastOne() {
        MissedPackets missed = new MissedPackets();
        assertFalse(missed.holdsBans(START));
        missed.missed(START);
        missed.missed(START + 30L * SECOND);
        assertTrue(missed.holdsBans(START + 89L * SECOND));
        assertFalse(missed.holdsBans(START + 90L * SECOND));
    }

    @Test
    void neverForMoreThanThreeMinutesASession() {
        MissedPackets missed = new MissedPackets();
        int held = 0;
        for (int s = 0; s < 3600; s++) {
            missed.missed(START + s * SECOND);
            held += missed.holdsBans(START + s * SECOND) ? 1 : 0;
        }
        assertTrue(held >= 179 && held <= 180, "held " + held + " s of an hour of failures");
    }
}
