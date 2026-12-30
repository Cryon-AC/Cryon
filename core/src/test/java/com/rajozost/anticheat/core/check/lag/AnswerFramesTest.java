package com.rajozost.anticheat.core.check.lag;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link AnswerFrames}: which clients show frames without a tick. */
class AnswerFramesTest {

    private static final long MS = 1_000_000L;
    private static final long JITTER = 12 * MS;

    private final AnswerFrames frames = new AnswerFrames();
    private long now = 5_000_000_000L;

    /** One client tick 50 ms after the last, whose latest answer arrived {@code before} ms ahead of it. */
    private void tick(long before) {
        now += 50 * MS;
        frames.onAnswer(now - before * MS);
        frames.onTick(now);
    }

    @Test
    void aClientThatAnswersInItsTicksShowsNone() {
        assertFalse(frames.betweenTicks(JITTER, false), "nothing seen yet");
        for (int i = 0; i < 40; i++) {
            tick(i % 3);
            assertFalse(frames.betweenTicks(JITTER, false));
        }
    }

    @Test
    void oneSplitPairIsJitterTwoAreFrames() {
        tick(33);
        assertFalse(frames.betweenTicks(JITTER, false));
        tick(0);
        tick(13);
        assertTrue(frames.betweenTicks(JITTER, false));
        assertFalse(frames.betweenTicks(13 * MS, false), "a line that splits packets by 13 ms");
    }

    @Test
    void theyAreForgottenAfterEightAnsweredTicks() {
        tick(30);
        tick(30);
        for (int i = 0; i < AnswerFrames.TICKS - 2; i++) {
            tick(0);
            assertTrue(frames.betweenTicks(JITTER, false));
        }
        tick(0);
        assertFalse(frames.betweenTicks(JITTER, false));
    }

    @Test
    void onlyTicksWithAnAnswerCount() {
        tick(30);
        tick(30);
        for (int i = 0; i < 100; i++) {
            now += 50 * MS;
            frames.onTick(now);
        }
        assertTrue(frames.betweenTicks(JITTER, false));
    }

    @Test
    void aLongGapAfterAnAnswerIsOneTick() {
        now += 50 * MS;
        frames.onAnswer(now);
        now += 60_000 * MS;
        frames.onTick(now);
        assertFalse(frames.betweenTicks(JITTER, false));
        for (int i = 0; i < AnswerFrames.TICKS; i++) {
            tick(0);
        }
        assertFalse(frames.betweenTicks(0, false));
    }

    /**
     * 1.9-1.21.1: an idle tick sends nothing, so at 10 fps an answer's next flying packet can come a frame or more
     * later although the answer's own frame ran a tick.
     */
    @Test
    void aSkippedTickIsNoFrameWithoutOne() {
        for (int i = 0; i < AnswerFrames.TICKS; i++) {
            now += 200 * MS;
            frames.onAnswer(now - 100 * MS);
            frames.onTick(now);
        }
        assertTrue(frames.betweenTicks(JITTER, false));
        assertFalse(frames.betweenTicks(JITTER, true));
        tick(30);
        tick(30);
        assertTrue(frames.betweenTicks(JITTER, true));
    }

    /** {@code n} times: ticks {@code apart} ms after each other, an answer that waited for them, and {@code draw} ms more. */
    private void slowFrames(int n, int ticks, long apart, long draw) {
        frames.onAnswer(now);
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < ticks; k++) {
                now += (apart + (k == 0 ? draw : 0)) * MS;
                frames.onTick(now, k == 0);
            }
            frames.onAnswer(now + MS);
            assertEquals(ticks > 1, frames.onHeld());
        }
    }

    private void assertUnknown() {
        assertFalse(frames.full());
        assertFalse(frames.quick());
    }

    /** Whatever its ticks take, the computer draws a frame between those of one frame and of the next. */
    @Test
    void ticksRightBehindEachOtherFillTheFrames() {
        for (long apart : new long[]{25, 40, 47, 50, 53, 60, 95}) {
            now += 11_000 * MS;
            slowFrames(3, 3, apart, 10);
            assertUnknown();
            slowFrames(1, 3, apart, 10);
            assertTrue(frames.full(), apart + " ms a tick");
            assertFalse(frames.quick());
        }
    }

    /** A computer that catches up runs each tick as soon as the one before it is done. */
    @Test
    void ticksBeforeTheirTimeFillTheFrames() {
        slowFrames(4, 3, 42, 0);
        assertTrue(frames.full());
        now += 11_000 * MS;
        slowFrames(4, 3, 49, 0);
        assertTrue(frames.quick());
    }

    @Test
    void ticksRunWhenTheyAreDueWhileAnAnswerIsHeld() {
        for (int i = 0; i < 12; i++) {
            for (int k = 0; k < 4; k++) {
                now += (i + k) % 2 == 0 ? 47 * MS : 53 * MS;
                frames.onTick(now);
            }
            frames.onAnswer(now + 10 * MS);
            assertTrue(frames.onHeld());
            assertFalse(frames.full());
        }
        assertTrue(frames.quick());
    }

    @Test
    void framesWithOneTickShowNothing() {
        slowFrames(20, 1, 40, 10);
        assertUnknown();
    }

    @Test
    void aFrozenComputerCatchesUpInNoTime() {
        slowFrames(20, 6, 2, 100);
        assertUnknown();
    }

    /** A freeze between two frames is no drawing. */
    @Test
    void aFreezeShowsNothing() {
        for (int i = 0; i < 8; i++) {
            slowFrames(1, 4, 50, 0);
            now += 300 * MS;
        }
        assertUnknown();
    }

    /** The client reads its mouse between two frames, so the second one began without an answer. */
    @Test
    void aTurnShowsANewFrame() {
        slowFrames(6, 4, 35, 10);
        assertTrue(frames.full());
        assertFalse(frames.turned());
        for (int k = 0; k < 4; k++) {
            now += 35 * MS;
            frames.onTick(now, true);
        }
        frames.onAnswer(now + MS);
        assertFalse(frames.onHeld());
        assertTrue(frames.turned());
        assertUnknown();
        slowFrames(1, 4, 35, 10);
        assertTrue(frames.full());
        assertFalse(frames.turned());
    }

    @Test
    void onlyTicksThatAHeldAnswerWaitedForCount() {
        for (int i = 0; i < 40; i++) {
            now += (i % 3 == 0 ? 45 : 35) * MS;
            frames.onTick(now);
            if (i % 3 == 2) {
                frames.onAnswer(now + MS);
            }
        }
        assertUnknown();
    }

    /** A line that lost packets before a fight showed a quick game, and the fight may slow it down. */
    @Test
    void theFirstSlowFrameLeavesItOpen() {
        slowFrames(9, 4, 50, 0);
        assertTrue(frames.quick());
        slowFrames(2, 4, 50, 12);
        assertUnknown();
        slowFrames(2, 4, 50, 12);
        assertTrue(frames.full());
    }

    @Test
    void theLastEightFramesOfTenSecondsCount() {
        slowFrames(10, 4, 35, 10);
        assertTrue(frames.full());
        slowFrames(9, 4, 50, 0);
        assertTrue(frames.quick());
        now += 11_000 * MS;
        slowFrames(3, 4, 35, 10);
        assertUnknown();
    }
}
