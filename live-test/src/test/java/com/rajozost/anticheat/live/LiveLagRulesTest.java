package com.rajozost.anticheat.live;

import org.junit.jupiter.api.Test;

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
        for (String c : new String[] {"TimerA", "SpeedA", "SpeedB", "FlyA", "FlyB", "PhaseA", "PhaseB", "PhaseC", "PhaseD", "PredictionA",
                "NoSlowA", "InventoryWalkA", "BlinkB", "BlinkC", "BlinkD", "BlinkE", "BlinkF"}) {
            assertTrue(LiveLagTest.SETBACK_CHECKS.matcher(c).matches(), c);
        }
        for (String c : new String[] {"SpeedC", "StepA", "StepB", "BlinkA", "BlinkG", "GroundSpoofA", "NoSlowB",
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
     * when held short of its twin's way per knockback or above its highest point. Only the fighter pair stays known
     * (each twin is hit by its own fighter, at its own times), and only for those two measures.
     */
    @Test
    void theKnockbackGapIsKnownOnlyForTheFighterPair() {
        LiveLagTest.Lagged velo = bot("LagVelocity6", false);
        LiveLagTest.Lagged fixed = bot("LagVeloFixed6", false);
        assertNull(LiveLagTest.known(fixed, "pushed 1.68 per hit, its legit twin 2.24"));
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
