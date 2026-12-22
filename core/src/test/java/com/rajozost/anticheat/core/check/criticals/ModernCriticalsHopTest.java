package com.rajozost.anticheat.core.check.criticals;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.sim.ModernClientSimulation;
import com.rajozost.anticheat.core.sim.ModernClientSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CriticalsE for 1.9+ clients: PredictionA's movement code of the release tells a mini jump from its own hops. */
class ModernCriticalsHopTest {

    private static final int[] RELEASES = {Protocols.V1_9, 340, Protocols.V1_13, Protocols.V1_14, 578, 754,
        Protocols.V1_18_2, 765, Protocols.V1_20_5, Protocols.V1_21, 769, Protocols.V1_21_5, Protocols.V1_21_11};
    private static final CheckSettings SETTINGS = CheckConfig.defaultSettings(CheckType.CRITICALS_E);

    private static CriticalsHop run(int protocol, long seed, Cheat cheat, boolean tickEnd) {
        MovementPredictor predictor = new MovementPredictor();
        CriticalsHop hop = new CriticalsHop();
        UUID uuid = new UUID(0, 1);
        ModernClientSimulation.run(protocol, seed, 4000, cheat, tickEnd, (i, t, w, c) -> {
            predictor.tick(w, t);
            hop.tick(predictor, t, SETTINGS, v -> { }, uuid, "p", 0L);
        });
        return hop;
    }

    @Test
    void hopsOfEveryReleasePass() {
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                long criticals = 0;
                for (long seed = 1; seed <= 8; seed++) {
                    CriticalsHop hop = run(protocol, seed, Cheat.NONE, tickEnd);
                    assertEquals(0, hop.failures(), Protocols.name(protocol) + " seed " + seed);
                    criticals += hop.criticals();
                }
                System.out.printf("1.9+ CriticalsE legit %s%s: %d criticals, 0 failed%n", Protocols.name(protocol),
                        tickEnd ? " tick end" : "", criticals);
                assertTrue(criticals > 40, Protocols.name(protocol) + " criticals " + criticals);
            }
        }
    }

    @Test
    void miniJumpsFail() {
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                long criticals = 0;
                long failed = 0;
                for (long seed = 1; seed <= 4; seed++) {
                    CriticalsHop hop = run(protocol, seed, Cheat.MINI_JUMP, tickEnd);
                    assertTrue(hop.violations() > 0, Protocols.name(protocol) + " seed " + seed);
                    criticals += hop.criticals();
                    failed += hop.failures();
                }
                System.out.printf("1.9+ CriticalsE mini jump %s%s: %d criticals, %d failed%n",
                        Protocols.name(protocol), tickEnd ? " tick end" : "", criticals, failed);
            }
        }
    }
}
