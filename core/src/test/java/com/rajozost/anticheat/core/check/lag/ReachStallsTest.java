package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** FakeLagD's second sign: stalls that hold the moment a target comes into reach, against stalls at any moment. */
class ReachStallsTest {

    private static final double IN = 2.0D;
    private static final double OUT = 4.0D;

    private final ReachStalls stalls = new ReachStalls();

    private void ticks(int n, double distance) {
        for (int i = 0; i < n; i++) {
            stalls.tick(distance);
        }
    }

    /** One round of a fight, 40 ticks in reach and 10 out of it, with the last {@code n} out (and one in) at once. */
    private double stallAtTheApproach(int n) {
        ticks(40, IN);
        ticks(10 - n, OUT);
        stalls.stallBegins();
        ticks(n, OUT);
        stalls.tick(IN);
        return stalls.stallEnded(n + 1);
    }

    @Test
    void stallsThatHoldEveryApproachFail() {
        double log = 0.0D;
        int n = 0;
        while (log > -FlushChecks.REACH_LOG && n < 100) {
            double next = stallAtTheApproach(3);
            assertTrue(next <= log, "each one makes it less likely: " + next + " after " + log);
            log = next;
            n++;
        }
        assertTrue(n >= 4 && n <= 10, n + " stalls");
        assertEquals(n, stalls.odds.hits);
        assertEquals(n, stalls.odds.size());
    }

    /** The share is of the ticks after which the target comes into reach within n more; a quarter on top. */
    @Test
    void theChanceIsTheFightsOwn() {
        for (int round = 0; round < 50; round++) {
            ticks(40, IN);
            ticks(10, OUT);
        }
        stallAtTheApproach(3);
        // 2,551 ticks with 51 approaches of 10 ticks: 4 of each count for a stall of 4; the prior is 200 ticks at 4 x 5 %.
        assertEquals(1.25D * (51 * 4 + 200 * 0.2D) / (2_551 + 200), stalls.odds.expected, 1e-9);
        assertEquals(1, stalls.odds.hits);
    }

    /** A target that is out of reach for a tick at a time comes into it after one tick, however long the stall. */
    @Test
    void anAbsenceCountsForItsOwnTicksOnly() {
        for (int round = 0; round < 100; round++) {
            ticks(9, IN);
            ticks(1, OUT);
        }
        stalls.stallBegins();
        ticks(5, IN);
        stalls.stallEnded(5);
        // 100 approaches of one tick among 1,005 ticks.
        assertEquals(1.25D * (100 + 200 * 0.25D) / (1_005 + 200), stalls.odds.expected, 1e-9);
    }

    /** The share is halved every 3,000 ticks: a player who now fights in the open is not judged by an old duel. */
    @Test
    void theChanceFollowsTheFight() {
        for (int round = 0; round < 500; round++) {
            ticks(10, IN);
            ticks(10, OUT);
        }
        for (int round = 0; round < 100; round++) {
            ticks(190, IN);
            ticks(10, OUT);
        }
        stallAtTheApproach(3);
        // 2 % of the ticks now and 20 % before; the prior holds it at 5 %, all ticks together would give 10 %.
        assertTrue(stalls.odds.expected < 0.06D, "chance " + stalls.odds.expected);
    }

    /** The limit is 2.9 blocks to the nearest point of the box. */
    @Test
    void theLimitOfReach() {
        ticks(20, 2.95D);
        stalls.stallBegins();
        ticks(2, 2.95D);
        assertEquals(0.0D, stalls.stallEnded(2));
        stalls.stallBegins();
        ticks(1, 2.95D);
        ticks(1, 2.85D);
        assertTrue(stalls.stallEnded(2) < 0.0D);
    }

    @Test
    void stallsAtAnyMomentDoNot() {
        SplittableRandom random = new SplittableRandom(4);
        int failures = 0;
        int hits = 0;
        for (int i = 0; i < 20_000; i++) {
            // A fight whose approaches come at random: 1 to 30 ticks in reach, 1 to 20 out of it.
            int n = 2 + random.nextInt(6);
            int before = 5 + random.nextInt(40);
            for (int k = 0; k < before; k++) {
                next(random);
            }
            stalls.stallBegins();
            for (int k = 0; k < n; k++) {
                next(random);
            }
            double log = stalls.stallEnded(n);
            hits += log < 0.0D ? 1 : 0;
            if (log <= -FlushChecks.REACH_LOG) {
                failures++;
                stalls.odds.clear();
            }
        }
        assertEquals(20_000, stalls.judged());
        assertTrue(hits > 1_500, hits + " stalls held an approach");
        assertEquals(0, failures);
    }

    private boolean in = true;
    private int left = 10;

    private void next(SplittableRandom random) {
        if (left-- == 0) {
            in = !in;
            left = in ? random.nextInt(30) : random.nextInt(20);
        }
        stalls.tick(in ? IN : OUT);
    }

    /** In reach before the stall, never in reach during it, or in and out of it again: only the last holds the moment. */
    @Test
    void onlyAnApproachDuringTheStallCounts() {
        ticks(20, IN);
        stalls.stallBegins();
        ticks(1, OUT);
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(3), "began in reach");
        ticks(5, OUT);
        stalls.stallBegins();
        ticks(3, OUT);
        assertEquals(0.0D, stalls.stallEnded(3), "still out of reach");
        stalls.stallBegins();
        ticks(1, OUT);
        ticks(1, IN);
        ticks(1, OUT);
        assertTrue(stalls.stallEnded(3) < 0.0D, "came into reach");
        assertEquals(3, stalls.judged());
    }

    /** One tick, more than a frame's ticks twice over, a target far away or unknown before the stall. */
    @Test
    void someStallsAreNotJudged() {
        ticks(50, OUT);
        stalls.stallBegins();
        ticks(1, IN);
        assertEquals(0.0D, stalls.stallEnded(1));
        ticks(5, OUT);
        stalls.stallBegins();
        ticks(20, OUT);
        ticks(1, IN);
        assertEquals(0.0D, stalls.stallEnded(21));
        ticks(5, 9.0D);
        stalls.stallBegins();
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(2));
        stalls.tick(Double.NaN);
        stalls.stallBegins();
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(2));
        assertEquals(0, stalls.judged());
    }

    /** Another target, or one that was out of sight, has not come into reach until it was seen out of it. */
    @Test
    void anotherTargetIsNoApproach() {
        ticks(30, OUT);
        stalls.retarget();
        stalls.stallBegins();
        ticks(3, IN);
        assertEquals(0.0D, stalls.stallEnded(3));
        assertEquals(0, stalls.judged(), "nothing was known of it before the stall");
        ticks(30, OUT);
        stalls.stallBegins();
        stalls.tick(OUT);
        stalls.retarget();
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(3));
        ticks(30, OUT);
        stalls.stallBegins();
        stalls.tick(9.0D);
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(3), "teleported from far away");
    }

    /** What failed is not counted twice. */
    @Test
    void theNextFailureNeedsNewStalls() {
        for (int failure = 0; failure < 3; failure++) {
            int n = 1;
            while (stallAtTheApproach(3) > -FlushChecks.REACH_LOG && n < 100) {
                n++;
            }
            assertTrue(n >= 4 && n <= 10, "failure " + failure + " after " + n + " stalls");
            assertEquals(n, stalls.odds.size());
            stalls.odds.clear();
        }
    }

    /** Old stalls leave the window, and the fight's share follows a player whose fights change. */
    @Test
    void theWindowForgets() {
        for (int i = 0; i < 200; i++) {
            stallAtTheApproach(3);
        }
        assertEquals(ReachStalls.WINDOW, stalls.odds.size());
        for (int i = 0; i < ReachStalls.WINDOW; i++) {
            ticks(20, OUT);
            stalls.stallBegins();
            ticks(3, OUT);
            assertEquals(0.0D, stalls.stallEnded(3));
        }
        stallAtTheApproach(3);
        assertEquals(1, stalls.odds.hits);
    }
}
