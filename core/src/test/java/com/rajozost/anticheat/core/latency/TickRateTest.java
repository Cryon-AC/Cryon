package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which tick lengths a client may run while the server's {@code /tick} packets are on their way. */
class TickRateTest {

    private static final long MS = 1_000_000L;

    private static void is(TickRate r, long shortest, long longest) {
        assertEquals(shortest + "-" + longest, r.shortest() / MS + "-" + r.longest() / MS);
    }

    @Test
    void bothLengthsUntilTheOldOneIsOver() {
        TickRate r = new TickRate();
        r.state(20F, false, 0);
        assertEquals(0, r.changes());
        r.state(10F, false, 5);
        is(r, 50, 100);
        r.onTick(5);
        is(r, 50, 100);
        r.onTick(6); // handled: the rest of this frame was counted at the old length
        r.onTick(6);
        is(r, 50, 100);
        r.onTick(7); // a later frame: its first tick began at the old length
        is(r, 50, 100);
        r.onTick(7);
        is(r, 100, 100);
        // Above 20 a client ticks no faster.
        r.state(100F, false, 7);
        is(r, 50, 100);
        for (int seq = 8; seq < 11; seq++) {
            r.onTick(seq);
        }
        is(r, 50, 50);
    }

    @Test
    void aFrozenGameTicksNormally() {
        TickRate r = new TickRate();
        r.state(5F, true, 0);
        assertEquals(0, r.changes());
        r.step(3, 1);
        is(r, 50, 200);
        int seq = 2;
        r.onTick(seq++); // first change handled
        r.onTick(seq++);
        r.onTick(seq++); // the freeze again: handled, three ticks to run
        is(r, 50, 200);
        for (int i = 0; i < 4; i++) {
            is(r, 50, 200);
            r.onTick(seq++);
        }
        r.onTick(seq);
        is(r, 50, 50);
    }

    /** {@code TickRateManager.frozenTicksToRun} stays when the rate changes: the steps left run at the new one. */
    @Test
    void stepsLeftRunAtARateSetDuringThem() {
        for (float before : new float[]{20F, 10F}) {
            TickRate r = new TickRate();
            r.state(before, true, 0);
            r.step(6, 0);
            r.state(4F, true, 0);
            for (int seq = 1; seq < 9; seq++) {
                assertEquals(250, r.longest() / MS, "tick " + seq + " from " + before);
                r.onTick(seq);
            }
            for (int seq = 9; seq < 30; seq++) {
                r.onTick(seq);
            }
            is(r, 50, 50);
            // None are left: a rate set now waits for the end of the freeze.
            r.state(5F, true, 30);
            is(r, 50, 50);
        }
    }

    @Test
    void moreChangesThanSlotsKeepEveryLength() {
        TickRate r = new TickRate();
        r.state(2F, false, 0);
        for (int i = 0; i < 40; i++) {
            r.state(i % 2 == 0 ? 20F : 10F, false, 0);
        }
        is(r, 50, 500);
        for (int seq = 1; seq < 60; seq++) {
            r.onTick(seq);
        }
        is(r, 100, 100);
    }

    @Test
    void aNewWorldTicksNormallyUntilItsState() {
        TickRate r = new TickRate();
        r.state(10F, false, 0);
        for (int seq = 1; seq < 5; seq++) {
            r.onTick(seq);
        }
        is(r, 100, 100);
        r.newWorld(5);
        r.state(10F, false, 5);
        is(r, 50, 100);
        for (int seq = 6; seq < 15; seq++) {
            r.onTick(seq);
        }
        is(r, 100, 100);
    }
}
