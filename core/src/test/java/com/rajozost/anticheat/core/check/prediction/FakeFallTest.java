package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.Translation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Falls made up for a mace's smash over several ticks, on a modern server of the client's release or another: what
 * PacketOrderF and TimerA cannot see ({@code MaceKillTest} has those of a single tick), and the same fights without them.
 */
class FakeFallTest {

    private static final int[] RELEASES = {Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5,
        Protocols.V1_21_11};
    /** A client and the server of another release it plays on: older, newer, and across each of the translators' steps. */
    private static final int[][] TRANSLATED = {{Protocols.V1_21, Protocols.V1_21_11}, {Protocols.V1_21, Protocols.V26_3},
        {Protocols.V1_21_4, Protocols.V1_21}, {Protocols.V1_21_5, Protocols.V1_21_11}, {Protocols.V1_21_11, Protocols.V1_21},
        {Protocols.V1_21_11, Protocols.V1_21_5}};
    private static final int[][] BEFORE_1_21 = {{Protocols.V1_20_5, Protocols.V1_20_5},
        {Protocols.V1_20_5, Protocols.V1_21_11}};
    private static final int SEEDS = 4;

    private static ModernMovementChecksTest.Outcome fight(int[] pair, int seed, Cheat cheat,
                                                          Consumer<ModernMovementSimulation> tweak) {
        return ModernMovementChecksTest.run(pair[0], seed, cheat, pair[0] >= Protocols.V1_21_2, sim -> {
            sim.server = pair[1];
            sim.fights = true;
            sim.stands = seed % 2 == 0;
            tweak.accept(sim);
        });
    }

    private static List<int[]> pairs() {
        List<int[]> pairs = new ArrayList<>(Arrays.asList(TRANSLATED));
        pairs.addAll(Arrays.asList(BEFORE_1_21));
        for (int release : RELEASES) {
            pairs.add(new int[] {release, release});
        }
        return pairs;
    }

    private static int seeds(int[] pair) {
        return pair[0] == pair[1] ? SEEDS : SEEDS / 2;
    }

    /** The made-up fall, of all fights the latest, that confirmed one of the checks. */
    private static long latest(List<int[]> pairs, Cheat cheat, Consumer<ModernMovementSimulation> tweak) {
        long latest = 0;
        for (int[] pair : pairs) {
            assertTrue(Translation.follows(pair[0], pair[1]), "PredictionA is on for " + Arrays.toString(pair));
            for (int seed = 0; seed < seeds(pair); seed++) {
                ModernMovementChecksTest.Outcome o = fight(pair, seed, cheat, tweak);
                assertTrue(o.sim.cheatTicks > 20, pair[0] + ", seed " + seed + ": " + o.sim.cheatTicks + " falls");
                long at = Math.min(o.confirmed.getOrDefault(CheckType.PREDICTION_A, Long.MAX_VALUE),
                        o.confirmed.getOrDefault(CheckType.GROUNDSPOOF_B, Long.MAX_VALUE));
                latest = Math.max(latest, at);
            }
        }
        return latest;
    }

    /** Little more than a smash needs, what a server takes in one move, and what status packets let it take. */
    @Test
    void aFallOfOneMoveATickIsCaught() {
        for (double height : new double[] {1.6D, 9.0D, 22.0D}) {
            long hit = latest(pairs(), Cheat.FAKE_FALL, sim -> sim.fallHeight = height);
            assertTrue(hit <= 3, height + " blocks: hit " + hit);
        }
    }

    @Test
    void landingsNotToldAreCaught() {
        List<int[]> before = Arrays.asList(BEFORE_1_21);
        List<int[]> pairs = pairs();
        pairs.removeAll(before);
        long from = latest(pairs, Cheat.KEEP_FALL, sim -> sim.holdJump = true);
        long old = latest(before, Cheat.KEEP_FALL, sim -> sim.holdJump = true);
        assertTrue(from <= 3 && old <= 4, "fall " + from + " from 1.21 on, " + old + " before");
    }

    @Test
    void theSameFightsWithoutThemPass() {
        for (int[] pair : pairs()) {
            for (int seed = 0; seed < seeds(pair); seed++) {
                boolean jumps = seed >= seeds(pair) / 2;
                assertEquals("{}", fight(pair, seed, Cheat.NONE, sim -> sim.holdJump = jumps).flags.toString());
            }
        }
    }
}
