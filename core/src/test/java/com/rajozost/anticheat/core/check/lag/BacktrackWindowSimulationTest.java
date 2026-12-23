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
        long[] c = new long[4];
        ctx.addAttackListener(new com.rajozost.anticheat.core.combat.AttackListener() {
            @Override
            public void onAttack(PlayerContext p, com.rajozost.anticheat.core.combat.AttackResult a) {
                int v = HitValidator.verdict(CheckConfig.defaults(), a);
                if (a.status == com.rajozost.anticheat.core.combat.AttackResult.Status.OK) {
                    c[0]++;
                }
                if (v == HitValidator.BACKTRACK || v == HitValidator.STALLED) {
                    c[1]++;
                    c[3] += v == HitValidator.STALLED ? 1 : 0;
                } else if (v != HitValidator.ALLOW) {
                    c[2]++;
                }
            }

            @Override
            public boolean acceptsMobs() {
                return true; // judged like the validator, which judges mobs
            }
        });
        ctx.addAttackListener(validator);
        new NetworkSimulation(cfg, ctx).run();
        return c;
    }

    private static long[] sum(LagNetworkSimulationTest.Scenario s) {
        long[] sum = new long[4];
        for (long seed = 1; seed <= 3; seed++) {
            long[] c = run(s.config(seed));
            for (int i = 0; i < 4; i++) {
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
     * 1 s cap), a rare 5 % loss retransmission and bad wifi both ways (about 1 in 500 hits at any frame rate over 30
     * seeds; seeds 1-3 happen to lose none at 60 fps). Those that are not the same as a cheat lose at most 1 in 8.
     */
    @Test
    void legitConnectionsKeepTheirHits() {
        java.util.Set<String> loses = new java.util.HashSet<>(java.util.Arrays.asList(
                "bad wifi only while fighting (worst case)", "downlink holds only while fighting",
                "bad wifi, fighting from the first second (duels)", "downlink holds 0.8-4.8 s every 8 s (alfa)",
                "loss 5% both ways, 40 ms", "steady 20 fps, fighting, bad wifi both ways, 1 burst/s 100-500 ms"));
        for (LagNetworkSimulationTest.Scenario s : LagNetworkSimulationTest.legit()) {
            if (s.config(1).fights.length == 0) {
                continue; // no fight, no hit to judge (the tabbed-out scenarios)
            }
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
                // 24 %: a client within the window shows the target on its way to the positions, not on them.
                assertTrue(c[1] * 5 > c[0], name + ": " + c[1] + "/" + c[0]);
            } else if (name.equals("Backtrack 250 ms") || name.equals("Backtrack 400 ms")) {
                assertTrue(c[1] * 10 > c[0] * 7, name + ": " + c[1] + "/" + c[0]);
            } else if (name.equals("FakeLag 300 ms")) {
                // #132: a hit that waited in the client's own uplink hold is judged as sent (UplinkClock), as one that
                // waited in a TCP stall, which it cannot be told from hit by hit; FakeLag and Blink judge the holds.
                assertEquals(0, c[1], name + ": " + c[1] + "/" + c[0]);
            } else if (name.equals("Blink 3000 ms, all held")) {
                // Beyond the uplink clock's 1 s credit: still judged by arrival.
                assertTrue(c[1] * 5 > c[0], name + ": " + c[1] + "/" + c[0]);
            }
        }
    }

    /** Slow lines (floor above 80 ms): judged since 2026-12-06, with a window of at least half the floor. */
    static java.util.List<LagNetworkSimulationTest.Scenario> slowLegit() {
        java.util.List<LagNetworkSimulationTest.Scenario> list = new java.util.ArrayList<>();
        list.add(new LagNetworkSimulationTest.Scenario("slow line 160 ms, loss 3%", c -> {
            slow(c, 80, 10);
            c.down.loss = 0.03;
            c.up.loss = 0.03;
        }));
        list.add(new LagNetworkSimulationTest.Scenario("slow line 160 ms, jitter 0-150 ms", c -> slow(c, 80, 150)));
        list.add(new LagNetworkSimulationTest.Scenario("slow line 160 ms, bad wifi 1 burst/s 100-500 ms", c -> {
            slow(c, 80, 10);
            c.down.burstsPerSecond = 1;
            c.down.burstMaxMs = 500;
            c.up.burstsPerSecond = 1;
            c.up.burstMaxMs = 500;
        }));
        list.add(new LagNetworkSimulationTest.Scenario("slow line 300 ms, loss 2%, jitter 60", c -> {
            slow(c, 150, 60);
            c.down.loss = 0.02;
            c.up.loss = 0.02;
        }));
        list.add(new LagNetworkSimulationTest.Scenario("slow line 160 ms, fighting from the first second, loss 3%", c -> {
            slow(c, 80, 10);
            c.down.loss = 0.03;
            c.up.loss = 0.03;
            c.fights = new long[][]{{1_000, 60_000}, {62_000, 118_000}};
        }));
        list.add(new LagNetworkSimulationTest.Scenario("slow line 160 ms, loss 3% only while fighting", c -> {
            slow(c, 80, 10);
            c.down.loss = 0.03;
            c.up.loss = 0.03;
            c.down.burstsPerSecond = 0.7;
            c.down.burstWindows = c.fights;
        }).indistinguishable());
        return list;
    }

    static java.util.List<LagNetworkSimulationTest.Scenario> slowCheats() {
        java.util.List<LagNetworkSimulationTest.Scenario> list = new java.util.ArrayList<>();
        for (long d : new long[]{150, 250, 400, 600}) {
            list.add(new LagNetworkSimulationTest.Scenario("Backtrack " + d + " ms on a 160 ms line", c -> {
                slow(c, 80, 10);
                c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                c.cheatMs = d;
            }));
        }
        for (long d : new long[]{300, 600}) {
            list.add(new LagNetworkSimulationTest.Scenario("Backtrack " + d + " ms on a 300 ms line", c -> {
                slow(c, 150, 20);
                c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                c.cheatMs = d;
            }));
        }
        list.add(new LagNetworkSimulationTest.Scenario("Blink 1500 ms on a 160 ms line", c -> {
            slow(c, 80, 10);
            c.cheat = NetworkSimulation.Cheat.BLINK;
            c.cheatMs = 1500;
            c.blinkHoldsKeepAlives = true;
        }));
        return list;
    }

    private static void slow(Config c, double oneWayMs, double jitterMs) {
        c.down.baseMs = oneWayMs;
        c.up.baseMs = oneWayMs;
        c.down.jitterMs = jitterMs;
        c.up.jitterMs = jitterMs;
    }

    /**
     * A lost segment on a slow line holds everything behind it for a round trip plus the retransmission timeout
     * (360 ms+ at 160 ms), longer than any window that still catches a Backtrack there; the 80 ms gate lost such hits
     * too (as stalled answers): 7, 0, 4, 4 of these scenarios before, 5, 3, 10, 4 now. At most 1 in 100.
     */
    @Test
    void slowLinesKeepTheirHits() {
        for (LagNetworkSimulationTest.Scenario s : slowLegit()) {
            long[] c = sum(s);
            assertEquals(0, c[2], s.name + ": reach or hitbox refused a legit hit");
            if (!s.indistinguishable) {
                assertTrue(c[1] * 100 < c[0], s.name + ": legit hits refused as Backtrack (" + c[1] + "/" + c[0] + ")");
            }
        }
        long[] c = sum(slowLegit().get(1));
        assertEquals(0, c[1], "slow line with jitter only: a legit hit was refused");
    }

    @Test
    void backtrackOnSlowLinesIsRefused() {
        for (LagNetworkSimulationTest.Scenario s : slowCheats()) {
            long[] c = sum(s);
            if (s.name.startsWith("Backtrack 150")) {
                continue;
            }
            if (s.name.startsWith("Backtrack")) {
                assertTrue(c[1] * 2 > c[0], s.name + ": " + c[1] + "/" + c[0]);
            }
        }
    }

    /**
     * Review 2026-12-20: a mob target had no fresh view (Backtrack on mobs was never refused), and filler attacks on
     * an unknown id kept the calm baseline at 0 (200 ms window). Both now refuse a 400 ms Backtrack; legit stays clean.
     */
    @Test
    void backtrackOnMobsAndWithFillerAttacksIsRefused() {
        for (int variant = 0; variant < 2; variant++) {
            for (boolean cheat : new boolean[]{false, true}) {
                Config c = new Config();
                if (variant == 0) {
                    c.mobType = 54;
                } else {
                    c.fillerAttackMs = 900;
                }
                if (cheat) {
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 400;
                }
                long[] r = run(c);
                String name = (variant == 0 ? "mob" : "filler") + (cheat ? " Backtrack 400 ms" : " legit");
                assertTrue(r[0] > 200, name + ": too few hits judged (" + r[0] + ")");
                if (cheat) {
                    assertTrue(r[1] * 2 > r[0], name + ": " + r[1] + "/" + r[0]);
                } else {
                    assertEquals(0, r[1] + r[2], name + ": a legit hit was refused");
                }
            }
        }
    }

    /**
     * A fight without a pause (#536): the calm jitter never gets known. Every answer of a constant Backtrack is late, which
     * a line that jitters or loses segments does not do.
     */
    @Test
    void backtrackInAFightWithoutAPauseIsRefused() {
        for (long hold : new long[]{0, 200, 300}) {
            for (double loss : new double[]{0, 0.03}) {
                Config c = new Config();
                c.durationMs = 34_000; // while the floor remembers the line before the fight
                c.fights = new long[][]{{5_000, c.durationMs}};
                c.down.loss = loss;
                c.up.loss = loss;
                c.down.tcp = true;
                c.up.tcp = true;
                if (hold > 0) {
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = hold;
                }
                long[] r = run(c);
                String name = "hold " + hold + " ms, loss " + loss + ": " + r[1] + "/" + r[0];
                assertTrue(r[0] > 150, name);
                if (hold > 0) {
                    assertTrue(r[1] * 2 > r[0], name);
                } else {
                    assertEquals(0, r[1] + r[2], name);
                }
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
            java.util.List<LagNetworkSimulationTest.Scenario> all = new java.util.ArrayList<>(legit
                    ? LagNetworkSimulationTest.legit() : LagNetworkSimulationTest.cheats());
            all.addAll(legit ? slowLegit() : slowCheats());
            for (LagNetworkSimulationTest.Scenario s : all) {
                long[] c = sum(s);
                System.out.printf("%s\t%-55s judged %6d  backtrack %5d (stalled %d)  reach/hitbox %4d%n",
                        legit ? "LEGIT" : "CHEAT", s.name, c[0], c[1], c[3], c[2]);
            }
        }
    }
}
