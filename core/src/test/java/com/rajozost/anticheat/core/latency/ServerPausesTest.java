package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerPausesTest {

    private static final long MS = 1_000_000L;

    @Test
    void aPauseIsTheGapLessOneTick() {
        ServerPauses pauses = new ServerPauses();
        pauses.onSent(0L);
        pauses.onSent(50L * MS);
        pauses.onSent(199L * MS);
        assertEquals(0L, pauses.between(0L, 200L * MS), "149 ms is no pause");
        pauses.onSent(499L * MS);
        assertEquals(250L * MS, pauses.between(0L, 500L * MS));
        assertEquals(99L * MS, pauses.between(400L * MS, 500L * MS), "only the part asked for");
        assertEquals(0L, pauses.between(0L, 200L * MS), "before it");
    }

    @Test
    void aPauseStillRunningCounts() {
        ServerPauses pauses = new ServerPauses();
        assertEquals(0L, pauses.between(0L, 1_000L * MS), "nothing sent yet");
        pauses.onSent(0L);
        assertEquals(0L, pauses.between(0L, 149L * MS));
        assertEquals(350L * MS, pauses.between(0L, 400L * MS));
    }
}
