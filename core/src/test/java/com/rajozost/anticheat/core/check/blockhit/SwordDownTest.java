package com.rajozost.anticheat.core.check.blockhit;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link SwordDown} on hand-made ticks: a block every fourth tick, the sword down for one or more ticks before it. */
class SwordDownTest {

    private static final double MS = 1e6;
    private static final int PERIOD = 4;

    private final SwordDown down = new SwordDown();
    private double highest;
    private int reports;
    private int blocksAtReport;
    private String text;

    /**
     * One tick whose packets arrive at {@code ms}, right after its frame's answers; {@code k} ticks before every
     * {@value #PERIOD}th tick's block the sword comes down.
     */
    private void tick(long i, double ms, int answers, int k) {
        answers(ms, answers);
        tick(i, ms, ms, k);
    }

    private void answers(double ms, int answers) {
        for (int a = 0; a < answers; a++) {
            down.answer(Math.round(ms * MS));
        }
    }

    /** The tick's own flying packet arrives at {@code flyingMs}, a release or block in it at {@code ms}. */
    private void tick(long i, double ms, double flyingMs, int k) {
        if (i % PERIOD == PERIOD - k) {
            down.released(Math.round(ms * MS));
        }
        if (i % PERIOD == 0) {
            down.blocked(Math.round(ms * MS));
        }
        String seen = down.tick(Math.round(flyingMs * MS));
        highest = Math.max(highest, down.evidence());
        if (seen != null) {
            if (reports++ == 0) {
                blocksAtReport = (int) ((i - SwordDown.AFTER) / PERIOD);
                text = seen;
            }
        }
    }

    @Test
    void anEvenLineIsWorthNothing() {
        for (int i = 0; i < 20_000; i++) {
            tick(i, i * 50.0D, 1, 1);
        }
        assertEquals(0.0D, highest, "every span ties with every other");
    }

    /** Jitter of up to 60 ms, a lost packet now and then (all ticks behind it wait for it), whatever the sword does. */
    @Test
    void theLineDoesNotKnowTheSword() {
        for (int seed = 1; seed <= 20; seed++) {
            Random random = new Random(seed);
            double last = 0.0D;
            double stalled = 0.0D;
            for (int i = 0; i < 40_000; i++) {
                double sent = i * 50.0D;
                if (random.nextInt(40) == 0) {
                    stalled = sent + 200.0D + random.nextInt(300);
                }
                last = Math.max(Math.max(last, stalled), sent + random.nextDouble() * 60.0D);
                tick(i, last, random.nextInt(3), 1 + seed % 3);
            }
        }
        assertEquals(0, reports, () -> "highest " + highest);
        assertTrue(highest < SwordDown.LIMIT * 0.7D, () -> "highest " + highest);
    }

    /** Seven short ones in a row, on a line where nothing else is ever short: fewer prove nothing. */
    @Test
    void ticksThatWaitForTheBlockAddUp() {
        for (int i = 0; i < 4_000 && reports == 0; i++) {
            // The release and its tick wait for the next block, one tick later.
            tick(i, (i % PERIOD == PERIOD - 1 ? i + 1 : i) * 50.0D, 1, 1);
        }
        assertNotNull(text);
        assertEquals("7 releases reached the server with the next block: 1.0 ticks with the sword down took 0ms",
                text.replace(',', '.'));
        // Half of the kept ticks come before the first span that is judged.
        assertEquals((SwordDown.KEPT - SwordDown.AFTER) / PERIOD + 6, blocksAtReport, "blocks");
        assertEquals(0.0D, down.evidence(), "starts over");
    }

    /**
     * Everything goes out with a block, that block's own tick with the next one: 1 of 4 spans of a tick is long, and it is
     * never the one with the sword down. A 3 in 4 chance each time, so it takes ten times as many blocks.
     */
    @Test
    void ticksThatAllWaitForTheBlockAddUp() {
        for (int i = 0; i < 4_000 && reports == 0; i++) {
            int in = i % PERIOD;
            double out = (i - in + PERIOD) * 50.0D;
            answers(in == 0 ? i * 50.0D : out, 1);
            tick(i, in == 0 ? i * 50.0D : out, out, 1);
        }
        assertNotNull(text);
        assertEquals("77 releases reached the server with the next block: 1.0 ticks with the sword down took 0ms",
                text.replace(',', '.'));
        assertEquals((SwordDown.KEPT - SwordDown.AFTER) / PERIOD + 76, blocksAtReport, "blocks");
    }

    /** The release and its tick wait for the block, the answers do not: they show that the client was running. */
    @Test
    void answersThatPassTheWaitingTicksDoNotExcuseThem() {
        for (int i = 0; i < 4_000; i++) {
            boolean waits = i % PERIOD == PERIOD - 1;
            answers(i * 50.0D + 20.0D, waits ? 1 : 0);
            tick(i, (waits ? i + 1 : i) * 50.0D, waits ? 0 : 1, 1);
        }
        assertTrue(reports > 0, () -> "highest " + highest);
    }

    /** Spam blocking (up two ticks, down two) through a stall of 5 s: 25 spans at once are one event. */
    @Test
    void oneBurstCountsOnce() {
        for (int i = 0; i < 4_000; i++) {
            tick(i, i >= 1_000 && i < 1_100 ? 1_100 * 50.0D : i * 50.0D, 1, 2);
        }
        assertEquals(0, reports);
        assertTrue(highest < 5.0D, () -> "highest " + highest);
    }

    /**
     * Every other hit makes the client's frame take 90 ms, and the hand always lets go in it: the first tick after it
     * reads the release 40 ms late, the next one puts the sword up on time.
     */
    @Test
    void aReleaseReadLateByALongFrameProvesNothing() {
        Random random = new Random(5);
        for (int i = 0; i < 40_000; i++) {
            boolean late = i % PERIOD == PERIOD - 1 && random.nextBoolean();
            tick(i, i * 50.0D + (late ? 40.0D : 0.0D), 1, 1);
        }
        assertEquals(0, reports);
        assertEquals(0.0D, highest, "the span gets back what its first tick was late");
    }

    /** Frames of 150 ms that always begin at the release: the block in their second tick follows at once. */
    @Test
    void ticksOfOneLongFrameProveNothing() {
        Random random = new Random(5);
        boolean late = false;
        for (int i = 0; i < 40_000; i++) {
            int in = (i + 1) % PERIOD; // 0: the release
            if (in == 0) {
                late = random.nextBoolean();
            }
            boolean frame = late && in < 3;
            tick(i, (frame ? i - in + 2 : i) * 50.0D, !frame ? 1 : in == 0 ? 3 : 0, 1);
        }
        assertEquals(0, reports);
        assertTrue(highest < 5.0D, () -> "highest " + highest);
    }

    @Test
    void aSwordDownForLongerIsNotJudged() {
        for (long i = 0; i < 8_000; i++) {
            // Seven ticks down of every ten, all of them waiting for the block.
            long in = i % 10;
            long nanos = Math.round((in >= 3 ? i - in + 10 : i) * 50.0D * MS);
            down.answer(nanos);
            if (in == 3) {
                down.released(nanos);
            } else if (in == 0) {
                down.blocked(nanos);
            }
            assertNull(down.tick(nanos));
        }
        assertEquals(0.0D, down.evidence());
    }
}
