package com.rajozost.anticheat.core.check.lag;

import org.junit.jupiter.api.Test;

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
}
