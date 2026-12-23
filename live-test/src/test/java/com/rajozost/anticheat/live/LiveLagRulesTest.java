package com.rajozost.anticheat.live;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link LiveLagTest}'s own rules, without a server: which checks count as setback checks, which problems are known
 * (and only those), and which S08 are the server's own corrections. The lines are as the CI run printed them.
 */
class LiveLagRulesTest {

    private static LiveLagTest.Lagged bot(String name, boolean legit) {
        return new LiveLagTest.Lagged(name, legit, 0.5D, 0.5D, 0.0F, null, LiveLagTest.PROFILES[2]);
    }

    /** Only the checks that set back with the default config: no log-only or non-mitigating ones. */
    @Test
    void setbackChecksAreTheDefaultMitigatingOnes() {
        for (String c : new String[] {"TimerA", "PhaseA", "PhaseB", "PhaseC", "PhaseD", "PredictionA",
                "NoSlowA", "InventoryWalkA", "BlinkB", "BlinkD", "BlinkE", "BlinkF"}) {
            assertTrue(LiveLagTest.SETBACK_CHECKS.matcher(c).matches(), c);
        }
        for (String c : new String[] {"BlinkG", "GroundSpoofA", "NoSlowB",
                "TimerB", "VelocityA", "PredictionAB"}) {
            assertFalse(LiveLagTest.SETBACK_CHECKS.matcher(c).matches(), c);
        }
    }

    /** #173 is fixed: a legit fighter's setbacks and PredictionA flags under lag fail the run again. */
    @Test
    void aLegitFightersSetbackIsNoLongerKnown() {
        LiveLagTest.Lagged hitter = bot("LagVeloHitter6", true);
        assertNull(LiveLagTest.known(hitter, "legit, set back 1 times while playing"));
        assertNull(LiveLagTest.known(hitter, "legit, flagged by setback checks {PredictionA=1}"));
        assertNull(LiveLagTest.known(bot("LagTwinHitter6", true), "legit, set back 2 times while playing"));
    }

    /**
     * #172 is fixed: the fixed anti-knockback pair (the same pushes at the same ticks as its twin) fails the run again
     * when its setbacks are too few, too short or too high. Only the fighter pair stays known
     * (each twin is hit by its own fighter, at its own times), and only for those two measures.
     */
    @Test
    void theKnockbackGapIsKnownOnlyForTheFighterPair() {
        LiveLagTest.Lagged velo = bot("LagVelocity6", false);
        LiveLagTest.Lagged fixed = bot("LagVeloFixed6", false);
        assertNull(LiveLagTest.known(fixed, "50 setbacks for 122 pushes"));
        assertNull(LiveLagTest.known(fixed, "moved 1.68 per setback, its legit twin 2.24 per push"));
        assertNull(LiveLagTest.known(fixed, "lifted 0.47 per push, its legit twin 0.42"));
        assertNull(LiveLagTest.known(fixed, "the server held it at y 7.393, its twin at most 7.201"));
        assertNull(LiveLagTest.known(fixed, "too few knockbacks to judge: 3, its twin 40"));
        assertNull(LiveLagTest.known(fixed, "cheat never set back"));
        assertTrue(LiveLagTest.known(velo, "pushed 2.38 per hit, its legit twin 2.96").startsWith("#172"));
        assertTrue(LiveLagTest.known(velo, "the server held it at y 7.267, its twin at most 6.231")
                .startsWith("#172"));
        assertNull(LiveLagTest.known(velo, "too few knockbacks to judge: 3, its twin 40"));
        assertNull(LiveLagTest.known(velo, "pushed 10.5, its legit twin 85.9"));
        assertNull(LiveLagTest.known(bot("LagGlide6", false),
                "the server held it at y 6.342, its twin at most 5.249"));
        assertNull(LiveLagTest.known(velo, "cheat never set back"));
        assertNull(LiveLagTest.known(velo, "setback loop: 2 setbacks and 2 S08 in the 5 s after the cheats stopped and"
                + " settled"));
        assertNull(LiveLagTest.known(bot("LagSpeed6", false), "pushed 2.38 per hit, its legit twin 2.96"));
    }

    /**
     * The fixed pair's numbers as CI and local runs gave them: the fewest setbacks (76 of 122 pushes, 69 % of the
     * twin's way) and the lowest highest point of the twin (6.797) are the line's luck, not the setbacks' fault.
     */
    @Test
    void theFixedPairIsJudgedPerSetback() {
        assertEquals("[]", fixedPair(76, 1.52D, 0.22D, 6.571D, 2.21D, 0.41D, 6.939D));
        assertEquals("[]", fixedPair(96, 2.03D, 0.26D, 6.900D, 2.31D, 0.46D, 6.797D));
        assertEquals("[]", fixedPair(103, 2.11D, 0.30D, 6.868D, 2.24D, 0.42D, 7.112D));
        assertEquals("[60 setbacks for 122 pushes]", fixedPair(60, 1.30D, 0.22D, 6.571D, 2.21D, 0.41D, 6.939D));
        // The first #172: a target per round trip that has moved one tick of the push, 47 % of the twin's way.
        assertEquals("[moved 1.33 per setback, its legit twin 2.21 per push]",
                fixedPair(95, 1.0387D, 0.22D, 6.571D, 2.21D, 0.41D, 6.939D));
        assertEquals("[lifted 0.47 per push, its legit twin 0.41]",
                fixedPair(76, 1.52D, 0.47D, 6.571D, 2.21D, 0.41D, 6.939D));
        assertEquals("[the server held it at y 7.930, its twin at most 6.939]",
                fixedPair(76, 1.52D, 0.22D, 7.930D, 2.21D, 0.41D, 6.939D));
    }

    /**
     * CI: ViaVelo21 at 7.842 while the four legit twins with the same pushes reached 6.471 to 7.934, its own 6.868, and
     * LagVeloFixed6 at 8.664 with its only twin at 7.048, where a legit twin of another run got to 8.67: how high a run
     * gets is the line's luck. Another schedule's or a cheat's height does not count.
     */
    @Test
    void theHighestPointIsThatOfAllTwinsOnTheSchedule() {
        LiveLagTest.Lagged own = twinAt(6.868D, true, true);
        assertEquals(LiveLagTest.HIGHEST_TWIN, LiveLagTest.highest(own, Arrays.asList(own, twinAt(7.934D, true, true),
                twinAt(9.5D, false, true), twinAt(9.5D, true, false))), 0.0D);
        assertEquals(8.934D, LiveLagTest.highest(own, Arrays.asList(own, twinAt(8.934D, true, true))), 0.0D);
        LiveLagTest.Lagged fighters = twinAt(6.2D, true, false);
        assertEquals(6.2D, LiveLagTest.highest(fighters, Arrays.asList(fighters, own)), 0.0D);
    }

    private static LiveLagTest.Lagged twinAt(double maxY, boolean legit, boolean fixedKnockback) {
        LiveLagTest.Lagged l = bot("LagFixedTwin6", legit);
        l.fixedKnockback = fixedKnockback;
        l.server = new double[] {0.5D, 4.0D, 0.5D, maxY, 122.0D, 270.0D, 0.42D, 2.3D};
        return l;
    }

    /** One push of the fixed schedule lifts a player this much: vanilla's vertical motion from 0.36. */
    @Test
    void onePushsRiseIsVanillas() {
        double y = 0.0D;
        for (double v = 0.36D; v > 0.0D; v = (v - 0.08D) * 0.98D) {
            y += v;
        }
        assertEquals(LiveLagTest.ONE_PUSH_RISE, y, 5.0E-4D);
    }

    /** The problems of a fixed pair after 122 pushes: way and rise per push, highest y. */
    private static String fixedPair(int setbacks, double way, double rise, double maxY, double twinWay,
                                    double twinRise, double twinMaxY) {
        LiveLagTest.Lagged fixed = bot("LagVeloFixed6", false);
        fixed.measure = LiveLagTest.Measure.PUSHED;
        fixed.fixedKnockback = true;
        fixed.setbacksAtGo = 1;
        fixed.setbacksEnd = 1 + setbacks;
        fixed.server = new double[] {0.5D, 4.0D, 0.5D, maxY, 122.0D, 122.0D * way, rise, 2.3D};
        LiveLagTest.Lagged twin = bot("LagFixedTwin6", true);
        twin.server = new double[] {0.5D, 4.0D, 0.5D, twinMaxY, 122.0D, 122.0D * twinWay, twinRise, 2.3D};
        List<String> problems = new ArrayList<>();
        LiveLagTest.measure(fixed, twin, twinMaxY, problems);
        return problems.toString();
    }

    /** A loop repeats: a cheat may get one late setback (a check's memory), never two; a legit bot none. */
    @Test
    void aLoopIsMoreThanOneLateSetbackOrAnyOnALegitBot() {
        LiveLagTest.Lagged timer = bot("LagTimer6", false);
        timer.setbacksSettled = 54;
        timer.setbacksEnd = 55;
        timer.s08Settled = 54;
        timer.s08End = 55;
        assertNull(LiveLagTest.loop(timer));
        timer.setbacksEnd = 56;
        assertTrue(LiveLagTest.loop(timer).startsWith("setback loop: 2 setbacks"));
        timer.setbacksEnd = 55;
        timer.s08End = 56;
        assertTrue(LiveLagTest.loop(timer).startsWith("setback loop: 1 setbacks and 2 S08"));
        LiveLagTest.Lagged walker = bot("LagWalker6", true);
        walker.setbacksSettled = 0;
        walker.setbacksEnd = 0;
        walker.s08Settled = 3;
        walker.s08End = 4;
        assertTrue(LiveLagTest.loop(walker).startsWith("setback loop: 0 setbacks and 1 S08"));
        walker.s08End = 3;
        assertNull(LiveLagTest.loop(walker));
    }

    /** The server's logged corrections, by exact name (LagSpeed2 is not LagSpeed22). */
    @Test
    void correctionsCountTheServersOwnLinesByExactName() {
        List<String> lines = Arrays.asList(
                "[10:48:22 WARN]: LagPhase6 moved wrongly!",
                "[10:48:22 WARN]: LagPhase6 moved wrongly!",
                "[10:48:23 WARN]: LagSpeed22 moved too quickly! 9.1,0.0,0.0 (9.1, 0.0, 0.0)",
                "[10:48:23 INFO]: [Cryon] LagPhase6 failed PhaseA x3",
                "[10:48:24 WARN]: LagSpeed2 moved too quickly! 9.1,0.0,0.0 (9.1, 0.0, 0.0)");
        assertEquals(2, LiveLagTest.corrections(lines, "LagPhase6"));
        assertEquals(1, LiveLagTest.corrections(lines, "LagSpeed2"));
        assertEquals(1, LiveLagTest.corrections(lines, "LagSpeed22"));
        assertEquals(0, LiveLagTest.corrections(lines, "LagWalker2"));
    }
}
