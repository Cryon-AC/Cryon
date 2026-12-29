package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Falls made up for a mace's smash over several ticks, on a modern server: what PacketOrderF and TimerA cannot see
 * ({@code MaceKillTest} has those of a single tick), and the same fights without them.
 */
class FakeFallTest {

    private static final int[] RELEASES = {Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5,
        Protocols.V1_21_11};
    private static final int SEEDS = 4;

    private static ModernMovementChecksTest.Outcome fight(int protocol, int seed, Cheat cheat,
                                                          Consumer<ModernMovementSimulation> tweak) {
        return ModernMovementChecksTest.run(protocol, seed, cheat, protocol >= Protocols.V1_21_2, sim -> {
            sim.server = protocol;
            sim.fights = true;
            sim.stands = seed % 2 == 0;
            tweak.accept(sim);
        });
    }

    /** The made-up fall, of all fights the latest, that confirmed one of the checks. */
    private static long latest(Cheat cheat, Consumer<ModernMovementSimulation> tweak) {
        long latest = 0;
        for (int protocol : RELEASES) {
            for (int seed = 0; seed < SEEDS; seed++) {
                ModernMovementChecksTest.Outcome o = fight(protocol, seed, cheat, tweak);
                assertTrue(o.sim.cheatTicks > 20, protocol + ", seed " + seed + ": " + o.sim.cheatTicks + " falls");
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
            long hit = latest(Cheat.FAKE_FALL, sim -> sim.fallHeight = height);
            assertTrue(hit <= 3, height + " blocks: hit " + hit);
        }
    }

    @Test
    void landingsNotToldAreCaught() {
        long landing = latest(Cheat.KEEP_FALL, sim -> sim.holdJump = true);
        assertTrue(landing <= 3, "landing " + landing);
    }

    @Test
    void theSameFightsWithoutThemPass() {
        for (int protocol : RELEASES) {
            for (int seed = 0; seed < SEEDS; seed++) {
                boolean jumps = seed >= 2;
                assertEquals("{}", fight(protocol, seed, Cheat.NONE, sim -> sim.holdJump = jumps).flags.toString());
            }
        }
    }
}
