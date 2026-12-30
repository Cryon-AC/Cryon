package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A fishing rod reeled in on a modern server pulls the client along by what only the client knows. */
class RodPullTest {

    private static final int[] RELEASES = {763, 765, Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_2, 774, 778};

    private static Consumer<ModernMovementSimulation> pulledEvery(int ticks) {
        return sim -> {
            sim.server = Protocols.V1_21_2;
            sim.rodEvery = ticks;
        };
    }

    @Test
    void onePulledByARodFailsNothing() {
        List<String> failed = new ArrayList<>();
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 6; seed++) {
                for (int every : new int[]{15, 60}) {
                    ModernMovementChecksTest.Outcome o = ModernMovementChecksTest.run(protocol, seed, Cheat.NONE, true,
                            pulledEvery(every));
                    if (!o.flags.isEmpty()) {
                        failed.add(protocol + " seed " + seed + " every " + every + ": " + o.flags + " " + o.details);
                    }
                }
            }
        }
        assertEquals(Collections.emptyList(), failed);
    }

    @Test
    void aRodHidesNoCheat() {
        for (int protocol : RELEASES) {
            for (Cheat cheat : new Cheat[]{Cheat.SPEED, Cheat.HOVER, Cheat.STRAFE}) {
                ModernMovementChecksTest.Outcome o = ModernMovementChecksTest.run(protocol, 1, cheat, true, pulledEvery(60));
                assertTrue(o.flags(CheckType.PREDICTION_A) > 100, protocol + " " + cheat + " " + o.flags);
            }
        }
    }
}
