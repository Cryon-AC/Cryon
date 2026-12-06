package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Server-side Backtrack window (BacktrackE in {@link HitValidator}) on the network simulator with a target that strafes
 * in front of the player: hits a legit client makes on a bad connection, and hits a Backtrack makes on positions the
 * target left before the attacker's ping window.
 */
class BacktrackWindowSimulationTest {

    /** {attacks judged, refused as Backtrack, refused for reach or hitbox}. */
    static long[] run(Config cfg) {
        cfg.movingTarget = true;
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        HitValidator validator = new HitValidator(CheckConfig::defaults);
        long[] c = new long[3];
        ctx.addAttackListener((p, a) -> {
            int v = HitValidator.verdict(CheckConfig.defaults(), a);
            if (a.status == com.rajozost.anticheat.core.combat.AttackResult.Status.OK) {
                c[0]++;
            }
            if (v == HitValidator.BACKTRACK || v == HitValidator.STALLED) {
                c[1]++;
            } else if (v != HitValidator.ALLOW) {
                c[2]++;
            }
        });
        ctx.addAttackListener(validator);
        new NetworkSimulation(cfg, ctx).run();
        return c;
    }

    private static long[] sum(LagNetworkSimulationTest.Scenario s) {
        long[] sum = new long[3];
        for (long seed = 1; seed <= 3; seed++) {
            long[] c = run(s.config(seed));
            for (int i = 0; i < 3; i++) {
                sum[i] += c[i];
            }
        }
        return sum;
    }

    /**
     * Legit connections whose downlink spikes while walking around too get a window as wide as those spikes, so no hit
     * is refused. Some legit cases do lose hits during their holds, by design (the target was not there any more):
     * bad wifi only while fighting and downlink holds only while fighting (the same signal as a cheat), a bad-wifi
     * player who fights from the first second (no calm baseline yet), downlink freezes of 0.8-4.8 s (beyond the
     * 1 s cap) and a rare 5 % loss retransmission. Those that are not the same as a cheat lose at most 1 in 8.
     */
    @Test
    void legitConnectionsKeepTheirHits() {
        java.util.Set<String> loses = new java.util.HashSet<>(java.util.Arrays.asList(
                "bad wifi only while fighting (worst case)", "downlink holds only while fighting",
                "bad wifi, fighting from the first second (duels)", "downlink holds 0.8-4.8 s every 8 s (alfa)",
                "loss 5% both ways, 40 ms"));
        for (LagNetworkSimulationTest.Scenario s : LagNetworkSimulationTest.legit()) {
            long[] c = sum(s);
            assertTrue(c[0] > 1000, s.name + ": too few hits judged (" + c[0] + ")");
            assertEquals(0, c[2], s.name + ": reach or hitbox refused a legit hit");
            if (!loses.contains(s.name)) {
                assertEquals(0, c[1], s.name + ": a legit hit was refused as Backtrack");
            } else if (!s.indistinguishable) {
                assertTrue(c[1] * 8 < c[0], s.name + ": more than 1 in 8 hits refused (" + c[1] + "/" + c[0] + ")");
            }
        }
    }

    @Test
    void backtrackHitsOnLeftPositionsAreRefused() {
        for (LagNetworkSimulationTest.Scenario s : LagNetworkSimulationTest.cheats()) {
            long[] c = sum(s);
            String name = s.name;
            if (name.equals("Backtrack 150 ms")) {
                assertTrue(c[1] * 4 > c[0], name + ": " + c[1] + "/" + c[0]);
            } else if (name.equals("Backtrack 250 ms") || name.equals("Backtrack 400 ms")) {
                assertTrue(c[1] * 10 > c[0] * 7, name + ": " + c[1] + "/" + c[0]);
            } else if (name.equals("FakeLag 300 ms") || name.equals("Blink 3000 ms")) {
                assertTrue(c[1] * 5 > c[0], name + ": " + c[1] + "/" + c[0]);
            }
        }
    }

    /** Prints every scenario: ./gradlew :core:test --tests '*BacktrackWindowSimulationTest*' -Dsim.debug=window -i. */
    @Test
    void report() {
        if (!"window".equals(System.getProperty("sim.debug"))) {
            return;
        }
        for (boolean legit : new boolean[]{true, false}) {
            for (LagNetworkSimulationTest.Scenario s : legit ? LagNetworkSimulationTest.legit()
                    : LagNetworkSimulationTest.cheats()) {
                long[] c = sum(s);
                System.out.printf("%s\t%-55s judged %6d  backtrack %5d  reach/hitbox %4d%n", legit ? "LEGIT" : "CHEAT",
                        s.name, c[0], c[1], c[2]);
            }
        }
    }
}
