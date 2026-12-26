package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** KillAuraH on 1.9+ clients: keys that turn against every turn of a silent aura (Movement fix). */
class ModernMoveFixTest {
    private static final int[] RELEASES = {Protocols.V1_9, Protocols.V1_12, Protocols.V1_14, Protocols.V1_18_2,
            Protocols.V1_21, Protocols.V1_21_5};

    private static ModernMovementChecksTest.Outcome fight(int protocol, long seed, double auraTurn, boolean moveFix) {
        return ModernMovementChecksTest.run(protocol, seed, Cheat.NONE, Protocols.sendsTickEnd(protocol), sim -> {
            sim.fights = true;
            sim.auraTurn = auraTurn;
            sim.moveFix = moveFix;
        });
    }

    @Test
    void movementFixIsKillAuraH() {
        for (int protocol : RELEASES) {
            ModernMovementChecksTest.Outcome o = fight(protocol, 77, 12.0D, true);
            assertTrue(o.prediction.moveFixViolations() > 0, protocol + ": at most "
                    + o.prediction.moveFix().maxWindow() + " of 16");
        }
    }

    /** The player's own turns, and a silent aura that leaves the keys alone. */
    @Test
    void otherFightsFailNothing() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 3; seed++) {
                ModernMovementChecksTest.Outcome o = fight(protocol, seed, seed == 3 ? 12.0D : 0.0D, false);
                assertEquals(0, o.prediction.moveFixFailures(), protocol + " seed " + seed);
                assertTrue(o.flags.isEmpty(), protocol + " seed " + seed + " " + o.flags + " " + o.details);
                assertTrue(o.prediction.moveFix().changes() > 20, "key changes " + o.prediction.moveFix().changes());
            }
        }
    }
}
