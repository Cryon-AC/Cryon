package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.spigot.PacketLogLimit.Gate;
import org.junit.jupiter.api.Test;

class PacketLogLimitTest {

    private static final long INTERVAL = 60_000_000_000L;

    @Test
    void emitsTheFirstThenDropsTheRestOfTheWindow() {
        Gate gate = new Gate(INTERVAL);
        assertEquals(0L, gate.onEvent(0L), "first event is emitted, nothing dropped yet");
        for (int i = 1; i <= 10_000; i++) {
            assertEquals(-1L, gate.onEvent(i), "further events inside the window are dropped");
        }
    }

    @Test
    void emitsAgainAfterTheWindowWithTheDroppedCount() {
        Gate gate = new Gate(INTERVAL);
        assertEquals(0L, gate.onEvent(0L));
        assertEquals(-1L, gate.onEvent(10L));
        assertEquals(-1L, gate.onEvent(20L));
        // 2 were dropped since the last emit; the next event past the window reports them.
        assertEquals(2L, gate.onEvent(INTERVAL));
        // The count resets with the new window.
        assertEquals(-1L, gate.onEvent(INTERVAL + 1L));
        assertEquals(1L, gate.onEvent(INTERVAL * 2L));
    }

    @Test
    void aLoneEventInEachWindowReportsNothingDropped() {
        Gate gate = new Gate(INTERVAL);
        assertEquals(0L, gate.onEvent(0L));
        assertEquals(0L, gate.onEvent(INTERVAL));
        assertEquals(0L, gate.onEvent(INTERVAL * 2L));
    }
}
