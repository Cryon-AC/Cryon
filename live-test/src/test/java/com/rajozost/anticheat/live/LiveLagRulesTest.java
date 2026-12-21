package com.rajozost.anticheat.live;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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

    private static final String UUID = "00000000-0000-3000-8000-000000000000";
    private static final String SPRINT_1 = "2026-12-21 10:48:33.222 LagVeloHitter6 " + UUID + " PredictionA count=1"
            + " confirmed=false buffer=1.30 magnitude=0.0300 ping=332.1ms Slow, off 0.03000 (tolerance 0.00001): sent"
            + " 3103.7277 4.0000 2.4367, predicted 3103.6982 4.0000 2.4425 (keys 1/1) [medium, net lagging now]";
    private static final String SPRINT_2 = "2026-12-21 10:48:50.292 LagVeloHitter6 " + UUID + " PredictionA count=2"
            + " confirmed=false buffer=1.30 magnitude=0.0300 ping=350.8ms Slow, off 0.03000 (tolerance 0.00001): sent"
            + " 3104.2415 4.0000 -1.2580, predicted 3104.2138 4.0000 -1.2695 (keys 1/1) [medium, net lagging now]";
    private static final String FLY = "2026-12-21 10:48:51.000 LagVeloHitter6 " + UUID + " PredictionA count=3"
            + " confirmed=true buffer=2.70 magnitude=0.0764 ping=464.0ms Fly, off 0.07644 (tolerance 0.00001): sent"
            + " 3100.5000 3.7060 0.5000, predicted 3100.5000 3.6296 0.5000 (keys 0/0)";

    @TempDir
    Path dir;

    private Violations log(String... lines) throws Exception {
        Path f = dir.resolve("violations.log");
        Files.write(f, Arrays.asList(lines), StandardCharsets.UTF_8);
        return Violations.read(f);
    }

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

    /**
     * #173 covers a legit fighter's PredictionA problems only while every PredictionA failure is sprint-sized and there
     * is at most one setback per failure; anything else (another size, more setbacks, a setback before play, another
     * bot, another check) still fails the run.
     */
    @Test
    void theSprintFalsePositiveIsKnownOnlyAsItWasSeen() throws Exception {
        Violations sprint = log(SPRINT_1, SPRINT_2);
        LiveLagTest.Lagged hitter = bot("LagVeloHitter6", true);
        assertTrue(LiveLagTest.known(hitter, "legit, set back 2 times while playing", sprint, 2).startsWith("#173"));
        assertTrue(LiveLagTest.known(hitter, "legit, flagged by setback checks {PredictionA=2}", sprint, 2)
                .startsWith("#173"));
        assertNull(LiveLagTest.known(hitter, "legit, set back 3 times while playing", sprint, 3));
        assertNull(LiveLagTest.known(hitter, "legit, set back 1 times before play", sprint, 0));
        assertNull(LiveLagTest.known(hitter, "legit, flagged by setback checks {PredictionA=2, SpeedA=1}", sprint, 2));
        assertNull(LiveLagTest.known(hitter, "legit, teleported 1 times while playing, neither by a setback nor by a"
                + " logged server correction", sprint, 2));
        assertNull(LiveLagTest.known(hitter, "legit, set back 2 times while playing", log(SPRINT_1, FLY), 2));
        assertNull(LiveLagTest.known(hitter, "legit, set back 1 times while playing", log(), 1));
        assertNull(LiveLagTest.known(bot("LagWalker6", true), "legit, set back 2 times while playing", sprint, 2));
    }

    /** #172 covers the anti-knockback bot's push and height measures, nothing else of it or of another bot. */
    @Test
    void theKnockbackGapIsKnownOnlyForItsPushMeasure() throws Exception {
        LiveLagTest.Lagged velo = bot("LagVelocity6", false);
        Violations none = log();
        assertTrue(LiveLagTest.known(velo, "pushed 10.5, its legit twin 85.9", none, 86).startsWith("#172"));
        assertTrue(LiveLagTest.known(velo, "the server held it at y 7.267, its twin at most 6.231", none, 88)
                .startsWith("#172"));
        assertNull(LiveLagTest.known(bot("LagGlide6", false), "the server held it at y 6.342, its twin at most 5.249",
                none, 117));
        assertNull(LiveLagTest.known(velo, "cheat never set back", none, 0));
        assertNull(LiveLagTest.known(velo, "setback loop: 2 setbacks and 2 S08 in the 5 s after the cheats stopped and"
                + " settled", none, 86));
        assertNull(LiveLagTest.known(bot("LagSpeed6", false), "pushed 10.5, its legit twin 85.9", none, 1));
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
                "[10:48:23 INFO]: [AC] LagPhase6 failed PhaseA x3",
                "[10:48:24 WARN]: LagSpeed2 moved too quickly! 9.1,0.0,0.0 (9.1, 0.0, 0.0)");
        assertEquals(2, LiveLagTest.corrections(lines, "LagPhase6"));
        assertEquals(1, LiveLagTest.corrections(lines, "LagSpeed2"));
        assertEquals(1, LiveLagTest.corrections(lines, "LagSpeed22"));
        assertEquals(0, LiveLagTest.corrections(lines, "LagWalker2"));
    }
}
