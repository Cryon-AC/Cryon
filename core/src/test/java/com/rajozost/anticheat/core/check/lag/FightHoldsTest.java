package com.rajozost.anticheat.core.check.lag;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a few holds in and out of combat say about a line that loses packets ({@link FightHolds}). */
class FightHoldsTest {

    private static final long SECOND = LagLine.SECOND;
    private static final int LINES = 5_000;

    /**
     * Lines that hold {@code perPacket} times for each packet, on a server that sends 50 a second in calm play and
     * {@code inFight} in a fight: how many of {@value #LINES} fail in a fight of 30 s after {@code calm} seconds.
     */
    private static int failed(int calm, double perPacket, double inFight) {
        int failed = 0;
        for (int seed = 0; seed < LINES; seed++) {
            Random random = new Random(seed);
            FightHolds line = new FightHolds(new LagLine(), InboundHolds.BACKTRACK_RATIO);
            boolean fails = false;
            for (int second = 0; second < calm + 30; second++) {
                boolean fighting = second >= calm;
                double packets = fighting ? inFight : 50.0D;
                line.addTime(FightHolds.keep(SECOND), 1.0D, fighting);
                line.addPackets(FightHolds.keep(SECOND), packets, fighting);
                if (random.nextDouble() < perPacket * packets) {
                    if (fighting) {
                        fails |= tooOften(line, second);
                    } else {
                        line.addCalm();
                    }
                }
            }
            failed += fails ? 1 : 0;
        }
        return failed;
    }

    private static boolean tooOften(FightHolds line, int second) {
        return line.tooOftenOnBadLine(line.addCombat(second * SECOND), InboundHolds.LOSSY_RATIO * line.busier(), 0.0D);
    }

    /** A line that loses every 200th or 500th packet may lose none in the seconds before a fight. */
    @Test
    void aShortCalmSaysLittleAboutTheLine() {
        for (int calm : new int[]{10, 15, 25, 60}) {
            for (double perPacket : new double[]{0.002D, 0.005D}) {
                int failed = failed(calm, perPacket, 50.0D);
                assertTrue(failed <= LINES / 1_000, failed + " of " + LINES + " after " + calm + " s, " + perPacket);
            }
        }
    }

    /** Where many fight, the server sends more, and the same line holds more often. */
    @Test
    void aLineHoldsMoreOftenWhereTheServerSendsMore() {
        for (int calm : new int[]{15, 60}) {
            int failed = failed(calm, 0.004D, 150.0D);
            assertTrue(failed <= LINES / 1_000, failed + " of " + LINES + " after " + calm + " s");
        }
    }

    /** A cheat that holds once a second in fights, on a line that never does. */
    @Test
    void holdsOfFightsAloneFailWithinSeconds() {
        for (int calm : new int[]{10, 30, 120}) {
            FightHolds line = new FightHolds(new LagLine(), InboundHolds.BACKTRACK_RATIO);
            line.addTime(1.0D, calm, false);
            line.addPackets(1.0D, 50.0D * calm, false);
            int first = 0;
            for (int second = 1; first == 0 && second <= 20; second++) {
                line.addTime(1.0D, 1.0D, true);
                line.addPackets(1.0D, 50.0D, true);
                first = tooOften(line, calm + second) ? second : 0;
            }
            assertTrue(first > 0 && first <= (calm < 20 ? 10 : 5), "first failure after " + first + " s, calm " + calm);
        }
    }

    /** A hold that waited for the client's frames counts from when it ended, not from when they were known. */
    @Test
    void holdsThatWaitedKeepTheirTime() {
        FightHolds line = new FightHolds(new LagLine(), InboundHolds.BACKTRACK_RATIO);
        for (int second : new int[]{1, 5, 21, 25}) {
            line.addUnsettled(second * SECOND);
        }
        line.settle(30 * SECOND, true);
        assertEquals(3, line.addCombat(30 * SECOND), "those of 21 and 25 s, and this one");
        assertEquals(3, line.addCombat(42 * SECOND), "the one of 25 s, and two");
        assertEquals(3, line.addCombat(46 * SECOND), "the last three");
    }

    /** ... and weighs as much as one that counted at once. */
    @Test
    void holdsThatWaitedDecayFromWhenTheyEnded() {
        for (int calm = 10; calm <= 600; calm += 2) {
            assertEquals(tooOftenAfterAFight(calm, false), tooOftenAfterAFight(calm, true), "after " + calm + " s of calm");
        }
    }

    /** Nine holds in a fight of 19 s, {@code waited}: known at its end. */
    private static boolean tooOftenAfterAFight(int calm, boolean waited) {
        FightHolds line = new FightHolds(new LagLine(), InboundHolds.BACKTRACK_RATIO);
        line.addTime(1.0D, calm, false);
        for (int hold = 0; hold < calm / 60; hold++) {
            line.addCalm();
        }
        for (int second = 1; second <= 19; second++) {
            line.addTime(FightHolds.keep(SECOND), 1.0D, true);
            if (second < 10 && waited) {
                line.addUnsettled(second * SECOND);
            } else if (second < 10) {
                line.addCombat(second * SECOND);
            }
        }
        line.settle(19 * SECOND, true);
        return line.tooOften(9);
    }

    @Test
    void holdsThatTheFramesExplainDoNotCount() {
        FightHolds line = new FightHolds(new LagLine(), InboundHolds.BACKTRACK_RATIO);
        line.addUnsettled(SECOND);
        line.addUnsettled(2 * SECOND);
        line.settle(3 * SECOND, false);
        line.settle(4 * SECOND, true);
        assertEquals(1, line.addCombat(5 * SECOND));
    }
}
