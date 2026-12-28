package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.Outcome;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.sim.ModernClientSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.TICKS;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PredictionA for 1.21.2+ clients whose keys and tick ends arrive ({@link InputRule#KEYS}, {@link InputRule#START}): the
 * movement is the reported keys', and a sprint starts by the sprint key or a double tap of the forward key.
 */
class ReportedKeysTest {

    private static final int[] RELEASES = {Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5, Protocols.V1_21_6,
        Protocols.V1_21_9, Protocols.V1_21_11, Protocols.V26_1, Protocols.V26_3, Protocols.V26_4, 779};
    private static final int EVERYTHING = ModernClientSimulation.SURFACES | ModernClientSimulation.JOINS
            | ModernClientSimulation.SHAPES;

    private static void failNothing(int features, long minJudged, Consumer<ModernMovementSimulation> tweak) {
        List<String> failures = new ArrayList<>();
        long taps = 0;
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 3; seed++) {
                long s = seed;
                Outcome o = run(protocol, seed, Cheat.NONE, true, features,
                        features == 0 ? 0 : ModernBlocks.VIA_JOINS | ModernBlocks.VIA_VINES, sim -> {
                            sim.holdJump = s == 3;
                            sim.doubleTaps = s == 2;
                            tweak.accept(sim);
                        });
                taps += o.sim.tapSprints;
                assertTrue(o.prediction.judged(InputRule.KEYS) > minJudged,
                        protocol + " judged " + o.prediction.judged(InputRule.KEYS));
                if (!o.flags.isEmpty()) {
                    failures.add(protocol + " seed " + seed + " " + o.flags + " " + o.details);
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
        assertTrue(taps > 10 * RELEASES.length, "double taps: " + taps);
    }

    @Test
    void legitClientFailsNothing() {
        failNothing(0, TICKS / 3, sim -> { });
    }

    @Test
    void legitClientOnEverySurfaceFailsNothing() {
        failNothing(EVERYTHING, TICKS / 5, sim -> { });
    }

    /** Items by the keys and by the server's flag byte, which also hands back a sprint, and screens. */
    @Test
    void legitClientUsingItemsFailsNothing() {
        failNothing(0, TICKS / 5, sim -> {
            sim.itemUse = true;
            sim.screens = true;
        });
    }

    @Test
    void legitClientOnALineThatLosesPacketsFailsNothing() {
        failNothing(0, TICKS / 5, sim -> sim.lossyLine = true);
    }

    @Test
    void otherKeysThanReportedFail() {
        expect(Cheat.WRONG_KEYS, InputRule.KEYS);
    }

    @Test
    void sprintWithoutTheKeyFails() {
        expect(Cheat.AUTO_SPRINT, InputRule.START);
    }

    /** ViaVersion on the proxy, or a release that sends none: nothing is held to keys nobody reported. */
    @Test
    void withoutReportsNothingIsJudged() {
        for (int protocol : new int[] {Protocols.V1_21, Protocols.V1_21_5}) {
            Outcome o = run(protocol, 1, Cheat.WRONG_KEYS, true, sim -> sim.keysReported = false);
            assertEquals(0L, o.prediction.judged(InputRule.KEYS));
            assertEquals(0L, o.prediction.broken(InputRule.KEYS));
        }
    }

    private static void expect(Cheat cheat, InputRule rule) {
        for (int protocol : RELEASES) {
            Outcome o = run(protocol, 1, cheat, true, sim -> { });
            assertTrue(o.prediction.broken(rule) > 0 && o.details.stream().anyMatch(d -> d.contains(rule.cheat)),
                    protocol + ": " + o.sim.cheatTicks + " ticks, " + o.prediction.broken(rule) + " failed "
                            + o.details);
        }
    }
}
