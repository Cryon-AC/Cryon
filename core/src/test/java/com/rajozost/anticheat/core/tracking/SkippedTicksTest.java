package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How many ticks without a flying packet a 1.9+ client may have run, and when the packets before it can tell. */
class SkippedTicksTest {

    private static final long TICK = SkippedTicks.TICK_NANOS;
    private static final long SLACK = SkippedTicks.SLACK_NANOS;

    private final SkippedTicks ticks = new SkippedTicks();
    private long now = 1_000_000_000L;

    /** {@code count} packets a tick apart, each {@code behind} the last server tick the client had answered. */
    private void inTime(int count, long behind) {
        for (int i = 0; i < count; i++) {
            now += TICK;
            ticks.record(now, now - behind);
        }
    }

    private int most(long behind) {
        return ticks.most(ticks.bound(now), now, now - behind);
    }

    @Test
    void packetsInTimeAreOneTickApart() {
        inTime(SkippedTicks.WINDOW, 80_000_000L);
        now += TICK;
        assertEquals(0, ticks.bound(now));
        assertEquals(0, most(80_000_000L));
        now += 2 * TICK;
        assertEquals(2, ticks.bound(now));
        assertEquals(2, most(80_000_000L));
    }

    @Test
    void nothingIsSureWhereEveryAnchorCameFurtherBehind() {
        inTime(SkippedTicks.WINDOW, 200_000_000L);
        now += TICK;
        assertEquals(0, most(200_000_000L - SLACK), "the slack the bound gives");
        assertEquals(1, most(200_000_000L - SLACK - 1L));
    }

    /** The burst after a stall: every packet at once, and the client's answers show how long it took to send them. */
    @Test
    void inABurstTheAnswersBoundTheSpan() {
        inTime(SkippedTicks.WINDOW, 2_000_000_000L);
        long last = now - 2_000_000_000L;
        for (int skipped = 0; skipped < 4; skipped++) {
            // Sent (1 + skipped) ticks after the packet before it; the client answered a server tick in each.
            last += (1 + skipped) * TICK;
            assertEquals(0, ticks.bound(now), "arrival times see one tick");
            assertEquals(1 + skipped, ticks.most(0, now, last), "a tick more than it was: the answers' phase");
            ticks.record(now, last);
        }
        // Two ticks in one frame: nothing answered between them.
        assertEquals(1, ticks.most(0, now, last + SLACK));
    }

    /** How far one anchor is behind is off by up to a tick (the client answers once a frame), so three must agree. */
    @Test
    void threeAnchorsInTimeAreEnough() {
        inTime(SkippedTicks.WINDOW, 400_000_000L);
        inTime(2, 50_000_000L);
        assertFalse(sure(50_000_000L));
        inTime(1, 50_000_000L);
        assertTrue(sure(50_000_000L));
        inTime(SkippedTicks.WINDOW - 3, 400_000_000L);
        assertTrue(sure(50_000_000L));
        inTime(1, 400_000_000L);
        assertFalse(sure(50_000_000L), "the first of them left the window");
    }

    @Test
    void withoutAnAnswerOrAnAnchorNothingSpeaksAgainstIt() {
        assertTrue(sure(50_000_000L));
        assertEquals(0, ticks.bound(now));
        inTime(3, 0L);
        assertTrue(sure(0L));
        assertTrue(sure(50_000_000L));
    }

    private boolean sure(long behind) {
        return ticks.sure(now + TICK, now + TICK - behind);
    }
}
