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

    /** {@code ticks} client ticks {@code apart} ms after each other, and then the answer that waited for them. */
    private boolean held(int ticks, long apart) {
        return held(ticks, apart, false);
    }

    private boolean held(int ticks, long apart, boolean skips) {
        for (int i = 0; i < ticks; i++) {
            now += apart * MS;
            frames.onTick(now);
        }
        now += 20 * MS;
        frames.onAnswer(now);
        return frames.onHeld(skips);
    }

    @Test
    void ticksRightBehindEachOtherFillTheFrames() {
        held(1, 50);
        assertTrue(held(3, 40));
        assertTrue(held(3, 40));
        assertFalse(frames.slowTicks(), "four ticks behind another one show nothing yet");
        assertTrue(held(3, 40));
        assertTrue(frames.slowTicks());
        assertFalse(held(1, 40), "a frame with one tick");
    }

    @Test
    void ticksThatNeedMoreTimeThanTheyHaveComeLate() {
        for (int i = 0; i < 3; i++) {
            held(3, 56);
        }
        assertTrue(frames.slowTicks());
    }

    @Test
    void aGapOfTwoTicksIsAnIdleOneOfAClientThatSkipsThem() {
        for (int i = 0; i < 3; i++) {
            held(3, 100, true);
        }
        assertFalse(frames.slowTicks());
        for (int i = 0; i < 3; i++) {
            held(3, 100);
        }
        assertTrue(frames.slowTicks());
    }

    @Test
    void ticksRunWhenTheyAreDueWhileAnAnswerIsHeld() {
        for (int i = 0; i < 10; i++) {
            held(3, i % 2 == 0 ? 33 : 67);
        }
        assertFalse(frames.slowTicks());
    }

    @Test
    void aFrozenComputerCatchesUpInNoTime() {
        for (int i = 0; i < 10; i++) {
            held(6, 2);
        }
        assertFalse(frames.slowTicks());
    }

    @Test
    void aTurnShowsANewFrame() {
        for (int i = 0; i < 10; i++) {
            for (int k = 0; k < 4; k++) {
                now += 35 * MS;
                frames.onTick(now, true);
            }
            frames.onAnswer(now);
            assertFalse(frames.onHeld(false), "the client ran a frame between the last two ticks and did not answer");
        }
        assertFalse(frames.slowTicks());
    }

    /** Frames of {@code ticks} ticks 50 ms long: the first turns the view, and so do the others if {@code later}. */
    private void slowFrames(int frames, int ticks, boolean first, boolean later) {
        for (int i = 0; i < frames; i++) {
            for (int k = 0; k < ticks; k++) {
                now += 50 * MS;
                this.frames.onTick(now, k == 0 ? first : later);
            }
            this.frames.onAnswer(now);
            this.frames.onHeld(false);
        }
    }

    @Test
    void theViewTurnsOnlyInAFramesFirstTick() {
        slowFrames(7, 3, true, false);
        assertTrue(frames.slowTicks(), "their time shows nothing");
        slowFrames(1, 3, true, true);
        assertFalse(frames.slowTicks(), "a frame began and did not answer");
        slowFrames(1, 3, true, false);
        assertFalse(frames.slowTicks(), "two still ticks");
        slowFrames(1, 3, true, false);
        assertTrue(frames.slowTicks());
    }

    @Test
    void aViewAtRestShowsNoFrames() {
        slowFrames(20, 3, false, false);
        assertFalse(frames.slowTicks());
    }

    @Test
    void onlyTicksThatAHeldAnswerWaitedForCount() {
        for (int i = 0; i < 40; i++) {
            now += 35 * MS;
            frames.onTick(now);
            if (i % 3 == 0) {
                frames.onAnswer(now);
            }
        }
        assertFalse(frames.slowTicks());
    }

    @Test
    void theLastSixteenOfThemCount() {
        for (int i = 0; i < 10; i++) {
            held(4, 35);
        }
        assertTrue(frames.slowTicks());
        for (int i = 0; i < 6; i++) {
            held(4, 50);
        }
        assertFalse(frames.slowTicks());
    }
}
