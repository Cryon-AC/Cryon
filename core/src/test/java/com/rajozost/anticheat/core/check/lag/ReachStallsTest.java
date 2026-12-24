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
        stalls.stallBegins(true, false);
        ticks(n, OUT);
        stalls.tick(IN);
        return stalls.stallEnded(n + 1, false);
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

    /** The first hits after an approach can make the client hitch: only a stall that was no hitch may count it. */
    @Test
    void aStallTheApproachMayHaveCausedIsNotJudged() {
        for (int ago = 0; ago < ReachStalls.BEFORE; ago++) {
            for (int proof = 0; proof < 4; proof++) {
                boolean framesRan = (proof & 1) != 0;
                boolean attacked = (proof & 2) != 0;
                ReachStalls s = new ReachStalls();
                s.tick(OUT);
                for (int i = 0; i <= ago; i++) {
                    s.tick(IN);
                }
                s.stallBegins(framesRan, attacked);
                s.tick(IN);
                s.stallEnded(1, false);
                boolean judged = framesRan || ago == 0 && !attacked;
                assertEquals(judged ? 1 : 0, s.judged(), ago + " ticks ago, " + framesRan + ", " + attacked);
                assertEquals(judged ? 1 : 0, s.odds.hits);
            }
        }
    }

    /** The share is of the ticks with an approach in the 4 before, the tick itself or the n after; a quarter on top. */
    @Test
    void theChanceIsTheFightsOwn() {
        for (int round = 0; round < 50; round++) {
            ticks(40, IN);
            ticks(10, OUT);
        }
        stallAtTheApproach(3);
        // 2,551 ticks with 51 approaches: 4 + 5 of the ticks around each for a stall of 4; the prior is 200 at 9 x 5 %.
        assertEquals(1.25D * (51 * 9 + 200 * 0.45D) / (2_551 + 200), stalls.odds.expected, 1e-9);
        assertEquals(1, stalls.odds.hits);
    }

    /** Approaches closer together than a stall's window share its ticks: each tick counts once. */
    @Test
    void approachesCloseTogetherShareTheirTicks() {
        ticks(600, IN);
        for (int round = 0; round < 100; round++) {
            ticks(3, IN);
            ticks(1, OUT);
        }
        stalls.stallBegins(true, false);
        ticks(5, IN);
        stalls.stallEnded(5, false);
        // 100 approaches 4 ticks apart, the first with all 10 ticks of its window, among 1,005 ticks.
        assertEquals(1.25D * (10 + 99 * 4 + 200 * 0.5D) / (1_005 + 200), stalls.odds.expected, 1e-9);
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
        // 4.5 % of the ticks now and 45 % before; the prior and the quarter hold it at 12 %, all ticks would give 22 %.
        assertTrue(stalls.odds.expected < 0.13D, "chance " + stalls.odds.expected);
    }

    /** The limit is 2.9 blocks to the nearest point of the box. */
    @Test
    void theLimitOfReach() {
        ticks(20, 2.95D);
        stalls.stallBegins(true, false);
        ticks(2, 2.95D);
        assertEquals(0.0D, stalls.stallEnded(2, false));
        ticks(5, 2.95D);
        stalls.stallBegins(true, false);
        ticks(1, 2.95D);
        ticks(1, 2.85D);
        assertTrue(stalls.stallEnded(2, false) < 0.0D);
    }

    @Test
    void stallsAtAnyMomentDoNot() {
        SplittableRandom random = new SplittableRandom(4);
        int failures = 0;
        int hits = 0;
        for (int i = 0; i < 20_000; i++) {
            // A fight whose approaches come at random: 1 to 30 ticks in reach, 1 to 20 out of it.
            int n = 2 + random.nextInt(6);
            int before = ReachStalls.BEFORE + random.nextInt(40);
            for (int k = 0; k < before; k++) {
                next(random);
            }
            stalls.stallBegins(true, false);
            for (int k = 0; k < n; k++) {
                next(random);
            }
            double log = stalls.stallEnded(n, false);
            hits += log < 0.0D ? 1 : 0;
            if (log <= -FlushChecks.REACH_LOG) {
                failures++;
                stalls.clear();
            }
        }
        assertEquals(20_000, stalls.judged());
        assertTrue(hits > 3_000, hits + " stalls held an approach");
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

    /** The approach up to 5 ticks before the stall or in its burst; not an older one, and not none. */
    @Test
    void onlyAnApproachAtTheStallCounts() {
        ticks(20, OUT);
        ticks(6, IN);
        stalls.stallBegins(true, false);
        ticks(3, IN);
        assertEquals(0.0D, stalls.stallEnded(3, false), "in reach 6 ticks before");
        ticks(5, OUT);
        stalls.stallBegins(true, false);
        ticks(3, OUT);
        assertEquals(0.0D, stalls.stallEnded(3, false), "still out of reach");
        ticks(5, OUT);
        stalls.stallBegins(true, false);
        ticks(1, OUT);
        ticks(1, IN);
        ticks(1, OUT);
        assertTrue(stalls.stallEnded(3, false) < 0.0D, "came into reach in its burst");
        ticks(5, OUT);
        ticks(5, IN);
        stalls.stallBegins(true, false);
        ticks(1, IN);
        assertTrue(stalls.stallEnded(1, false) < 0.0D, "came into reach 5 ticks before");
        assertEquals(4, stalls.judged());
    }

    /** One approach is not counted for two stalls: a line that stalls for a second would look like a cheat. */
    @Test
    void stallsThatShareAnApproachCountOnce() {
        ticks(50, OUT);
        stalls.tick(IN);
        for (int i = 0; i < 4; i++) {
            stalls.stallBegins(true, false);
            stalls.tick(IN);
            stalls.stallEnded(1, false);
        }
        assertEquals(1, stalls.judged());
        ticks(5, IN);
        stalls.stallBegins(true, false);
        stalls.tick(IN);
        stalls.stallEnded(1, false);
        assertEquals(2, stalls.judged());
    }

    /** On a line full of short stalls the long ones, each with its approach, still stand out. */
    @Test
    void longStallsAreCountedAloneToo() {
        double log = 0.0D;
        for (int i = 0; i < 12; i++) {
            for (int k = 0; k < 8; k++) {
                ticks(5, IN);
                stalls.stallBegins(true, false);
                stalls.tick(IN);
                stalls.stallEnded(1, false);
            }
            ticks(6, OUT);
            stalls.stallBegins(true, false);
            ticks(1, OUT);
            ticks(1, IN);
            log = stalls.stallEnded(2, true);
        }
        assertTrue(log <= -FlushChecks.REACH_LOG, "chance 10^" + log);
        assertEquals(12, stalls.odds.size());
    }

    /** More than a frame's ticks twice over, a target far away or unknown before the stall. */
    @Test
    void someStallsAreNotJudged() {
        ticks(50, OUT);
        stalls.stallBegins(true, false);
        ticks(20, OUT);
        ticks(1, IN);
        assertEquals(0.0D, stalls.stallEnded(21, false));
        ticks(5, 9.0D);
        stalls.stallBegins(true, false);
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(2, false));
        stalls.tick(Double.NaN);
        stalls.stallBegins(true, false);
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(2, false));
        assertEquals(0, stalls.judged());
    }

    /** Another target, or one that was out of sight, has not come into reach until it was seen out of it. */
    @Test
    void anotherTargetIsNoApproach() {
        ticks(30, OUT);
        stalls.retarget();
        stalls.stallBegins(true, false);
        ticks(3, IN);
        assertEquals(0.0D, stalls.stallEnded(3, false));
        assertEquals(0, stalls.judged(), "nothing was known of it before the stall");
        ticks(30, OUT);
        stalls.stallBegins(true, false);
        stalls.tick(OUT);
        stalls.retarget();
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(3, false));
        ticks(30, OUT);
        stalls.stallBegins(true, false);
        stalls.tick(9.0D);
        ticks(2, IN);
        assertEquals(0.0D, stalls.stallEnded(3, false), "teleported from far away");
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
            stalls.clear();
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
            stalls.stallBegins(true, false);
            ticks(3, OUT);
            assertEquals(0.0D, stalls.stallEnded(3, false));
        }
        stallAtTheApproach(3);
        assertEquals(1, stalls.odds.hits);
    }
}
