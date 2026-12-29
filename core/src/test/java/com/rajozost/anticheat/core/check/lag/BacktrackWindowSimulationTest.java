package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.sim.SimSocket;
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

    /** Confirmed failures of BacktrackE. */
    private static int flags(Config cfg) {
        cfg.movingTarget = true;
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        int[] flags = new int[1];
        ctx.addListeners(new CombatChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.BACKTRACK_E) {
                flags[0]++;
            }
        }));
        new NetworkSimulation(cfg, ctx).run();
        return flags[0];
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
     * No legit hit is refused: the window is as wide as the line's calm spikes, and where that is not known or not enough
     * (a fight from the first second, a downlink frozen for seconds, a lost packet), the kernel's acknowledgements show that
     * the client's machine had not received what the hit did not show. Only a line that holds packets in fights and never
     * while calm loses some: the same as a cheat with a switch on the line.
     */
    @Test
    void legitConnectionsKeepTheirHits() {
        for (LagNetworkSimulationTest.Scenario s : LagNetworkSimulationTest.legit()) {
            if (s.config(1).fights.length == 0) {
                continue; // no fight, no hit to judge (the tabbed-out scenarios)
            }
            long[] c = sum(s);
            assertTrue(c[0] > 1000, s.name + ": too few hits judged (" + c[0] + ")");
            assertEquals(0, c[2], s.name + ": reach or hitbox refused a legit hit");
            if (!s.indistinguishable) {
                assertEquals(0, c[1], s.name + ": a legit hit was refused as Backtrack");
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

    /**
     * An upload that only runs in the fights: the calm line shows no jitter, and every packet of the client's waits, its
     * answers as well as its hits. Its machine's acknowledgements wait with them, so nothing shows that it had received what
     * the hits do not show. Without them (a proxy) the hits are refused, but the ticks come as late: no flag.
     */
    @Test
    void anUploadInAFightIsNoBacktrack() {
        for (double depthMs : new double[]{100, 200, 400}) {
            for (double rampMs : new double[]{60, 1_500}) {
                for (long seed = 1; seed <= 2; seed++) {
                    String name = depthMs + " ms within " + rampMs + ", seed " + seed;
                    long[] c = run(upload(seed, depthMs, rampMs, 0));
                    assertTrue(c[0] > 150, name + ": too few hits judged (" + c[0] + ")");
                    assertEquals(0, c[1] + c[2], name + ": a legit hit was refused");
                    assertEquals(0, flags(upload(seed, depthMs, rampMs, 0)), name);
                    Config proxied = upload(seed, depthMs, rampMs, 0);
                    proxied.socket.relayMs = 8;
                    assertEquals(0, flags(proxied), name + ", behind a proxy");
                }
            }
        }
        long[] c = run(upload(1, 200, 1_500, 300));
        assertTrue(c[1] * 3 > c[0], "Backtrack 300 ms and an upload: " + c[1] + "/" + c[0]);
        assertTrue(flags(upload(1, 200, 1_500, 300)) > 5, "Backtrack 300 ms and an upload");
    }

    /**
     * Uploads of seconds through long fights, and calm too short between them to show the line's own rate. The queue rises and
     * falls, so the answers cross the window again and again: one pause of the line, not one hold after the other. Held as long
     * as a cheat holds them, the hits on the same line are refused still.
     */
    @Test
    void anUploadThatGoesOnIsOnePause() {
        for (long seed = 1; seed <= 6; seed++) {
            long[] legit = run(fullUpload(seed, 0));
            assertTrue(legit[0] > 400, "seed " + seed + ": too few hits judged (" + legit[0] + ")");
            assertEquals(0, legit[1], "seed " + seed + ": of " + legit[0] + " legit hits refused");
            assertTrue(run(fullUpload(seed, 200))[1] > 10, "seed " + seed + ": 200 ms of Backtrack let through");
        }
    }

    /**
     * The same behind a proxy: nothing but its late ticks shows that the line was full. They are later than its answers by
     * the wait for a frame, and one that ran several after a hitch sends them at once. Hits are refused, but none reported.
     */
    @Test
    void anUploadThatGoesOnBehindAProxyIsNoBacktrack() {
        for (double hitches : new double[]{0, 1}) {
            for (long seed = 1; seed <= 3; seed++) {
                String name = hitches + " hitches a second, seed " + seed;
                assertEquals(0, flags(proxied(fullUpload(seed, 0), hitches)), name);
                assertTrue(flags(proxied(fullUpload(seed, 300), hitches)) > 20, name + ": 300 ms of Backtrack let through");
            }
        }
    }

    private static Config proxied(Config c, double hitches) {
        c.socket.relayMs = 8;
        c.longFramesPerSecond = hitches;
        c.longFrameMinMs = 100;
        c.longFrameMaxMs = 220;
        return c;
    }

    private static Config fullUpload(long seed, long backtrackMs) {
        Config c = upload(seed, 300, 300, backtrackMs);
        c.up.shareSaw = 0.8;
        c.up.jitterMs = 15;
        c.up.shareEveryMs = 9_000;
        c.up.shareFromMs = 27_000;
        c.fights = new long[][]{{30_000, 60_000}, {64_000, 90_000}, {94_000, 118_000}};
        return c;
    }

    private static Config upload(long seed, double depthMs, double rampMs, long backtrackMs) {
        Config c = new Config();
        c.seed = seed;
        c.socket = new SimSocket();
        c.down.baseMs = 20;
        c.up.baseMs = 20;
        c.up.shareDepthMs = depthMs;
        c.up.shareRampMs = rampMs;
        c.up.shareEveryMs = 24_000;
        c.up.shareOnMs = 5_000;
        c.fights = new long[][]{{23_000, 31_000}, {47_000, 55_000}, {71_000, 79_000}, {95_000, 103_000}};
        if (backtrackMs > 0) {
            c.cheat = NetworkSimulation.Cheat.BACKTRACK;
            c.cheatMs = backtrackMs;
        }
        return c;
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
