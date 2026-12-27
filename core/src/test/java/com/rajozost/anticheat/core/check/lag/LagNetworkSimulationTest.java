package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.SimSocket;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.util.Chance;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.check.lag.lift.FightLiftChecks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lag checks against simulated networks ({@link NetworkSimulation}): every legit scenario (bad wifi, packet loss,
 * downlink holds, high ping, tab-out, freezes, all of it at once, and bad wifi that starts exactly when a fight does)
 * over several seeds must give no failure in any lag, ping or timer check; every lag cheat must be caught.
 */
class LagNetworkSimulationTest {

    private static final int SEEDS = 6;

    /** Failures per check of one run; confirmed ones are also counted under {@code confirmed}. */
    static Map<CheckType, Integer> run(Config cfg) {
        return run(cfg, new EnumMap<>(CheckType.class));
    }

    static Map<CheckType, Integer> run(Config cfg, Map<CheckType, Integer> confirmed) {
        Map<CheckType, Integer> failures = new EnumMap<>(CheckType.class);
        Consumer<Violation> count = v -> {
            failures.merge(v.check, 1, Integer::sum);
            if (v.confirmed) {
                confirmed.merge(v.check, 1, Integer::sum);
            }
        };
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        LagChecks lag = new LagChecks(CheckConfig::defaults, count::accept);
        ctx.addListeners(lag);
        PingSpoofChecks ping = new PingSpoofChecks(CheckConfig::defaults, count::accept);
        ctx.addListeners(ping);
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, count::accept);
        ctx.addTickListener(timer);
        ctx.addListeners(new FightLiftChecks(CheckConfig::defaults, count::accept));
        ctx.addListeners(new FlushChecks(CheckConfig::defaults, count::accept));
        new NetworkSimulation(cfg, ctx).run();
        return failures;
    }

    static final class Scenario {
        final String name;
        final Consumer<Config> setup;
        /** Legit, but on the wire the same as a cheat: not asserted, shown for the record (see the docs). */
        boolean indistinguishable;
        /** For a cheat: must be confirmed in every seed. */
        boolean mustCatch = true;

        Scenario(String name, Consumer<Config> setup) {
            this.name = name;
            this.setup = setup;
        }

        Scenario indistinguishable() {
            indistinguishable = true;
            return this;
        }

        Scenario notCaught() {
            mustCatch = false;
            return this;
        }

        Config config(long seed) {
            Config c = new Config();
            c.seed = seed;
            // The kernel's data only adds what the rules that read it may fail; the other rules do not look at it.
            c.socket = new SimSocket();
            setup.accept(c);
            return c;
        }
    }

    static List<Scenario> legit() {
        List<Scenario> list = new ArrayList<>();
        list.add(new Scenario("good line 10 ms", c -> { }));
        list.add(new Scenario("bad wifi both ways, 1 burst/s 100-500 ms", c -> {
            c.down.burstsPerSecond = 1;
            c.down.burstMaxMs = 500;
            c.up.burstsPerSecond = 1;
            c.up.burstMaxMs = 500;
        }));
        list.add(new Scenario("downlink holds 150-400 ms 1/s (Charli)", c -> {
            c.down.burstsPerSecond = 1;
            c.down.burstMinMs = 150;
            c.down.burstMaxMs = 400;
        }));
        list.add(new Scenario("downlink holds 0.8-4.8 s every 8 s (alfa)", c -> {
            c.down.burstsPerSecond = 0.12;
            c.down.burstMinMs = 800;
            c.down.burstMaxMs = 4800;
        }));
        list.add(new Scenario("uplink holds 150-600 ms 1/s", c -> {
            c.up.burstsPerSecond = 1;
            c.up.burstMinMs = 150;
            c.up.burstMaxMs = 600;
        }));
        list.add(new Scenario("loss 3% both ways", c -> {
            c.down.loss = 0.03;
            c.up.loss = 0.03;
        }));
        list.add(new Scenario("loss 5% both ways, 40 ms", c -> {
            c.down.baseMs = 20;
            c.up.baseMs = 20;
            c.down.loss = 0.05;
            c.up.loss = 0.05;
        }));
        list.add(new Scenario("high ping 200 ms, jitter 80", c -> {
            c.down.baseMs = 100;
            c.up.baseMs = 100;
            c.down.jitterMs = 80;
            c.up.jitterMs = 80;
        }));
        list.add(new Scenario("jitter 0-150 ms at 10 ms", c -> {
            c.down.jitterMs = 150;
            c.up.jitterMs = 150;
        }));
        list.add(new Scenario("tab-out 4 fps for 20 s, taking hits", c -> {
            c.slowFrames = new long[][]{{45_000, 65_000}, {20_000, 25_000}};
        }));
        list.add(new Scenario("low fps 15 the whole time", c -> c.fps = 15));
        // Tabbed out with an unfocused FPS cap (Lunar, OptiFine): frames on a fixed schedule, locked to the server's
        // ticks, so every transaction waits the same part of a frame (PingSpoofG, the owner 2026-12-19).
        for (int fps : new int[]{20, 10, 5, 4, 2, 30, 40}) {
            list.add(new Scenario("tabbed out, steady " + fps + " fps the whole time", c -> {
                c.fps = fps;
                c.steadyFrames = true;
                c.fights = new long[0][];
            }));
        }
        // On a LAN below ~16 fps most answers wait more than 60 ms for their frame (FakeLagB, live test 2026-12-19).
        for (int fps : new int[]{10, 4, 2}) {
            list.add(new Scenario("tabbed out on a LAN, steady " + fps + " fps", c -> lanTabbedOut(c, fps)));
        }
        list.add(new Scenario("steady 20 fps, fighting", c -> {
            c.fps = 20;
            c.steadyFrames = true;
        }));
        list.add(new Scenario("steady 20 fps, fighting, bad wifi both ways, 1 burst/s 100-500 ms", c -> {
            c.fps = 20;
            c.steadyFrames = true;
            c.down.burstsPerSecond = 1;
            c.down.burstMaxMs = 500;
            c.up.burstsPerSecond = 1;
            c.up.burstMaxMs = 500;
        }));
        list.add(new Scenario("freezes 0.3-5 s", c -> c.freezes = new long[][]{{5_000, 5_300}, {15_000, 16_200},
                {30_000, 35_000}, {50_000, 50_700}, {70_000, 72_000}, {85_000, 85_450}}));
        list.add(new Scenario("wifi power save: holds of 1-3 beacons (102 ms)", c -> {
            c.down.burstsPerSecond = 1.5;
            c.down.burstQuantumMs = 102;
            c.up.burstsPerSecond = 0.5;
            c.up.burstQuantumMs = 102;
        }));
        list.add(new Scenario("bad wifi, fighting from the first second (duels)", c -> {
            c.fights = new long[][]{{1_000, 60_000}, {62_000, 118_000}};
            c.down.burstsPerSecond = 1;
            c.down.burstMinMs = 150;
            c.down.burstMaxMs = 450;
            c.up.burstsPerSecond = 0.5;
        }));
        list.add(new Scenario("bad wifi only while fighting (worst case)", c -> {
            c.down.burstsPerSecond = 1.5;
            c.down.burstMaxMs = 500;
            c.up.burstsPerSecond = 1.5;
            c.up.burstMaxMs = 500;
            c.down.burstWindows = c.fights;
            c.up.burstWindows = c.fights;
        }).indistinguishable());
        list.add(new Scenario("downlink holds only while fighting", c -> {
            c.down.burstsPerSecond = 1.2;
            c.down.burstMinMs = 150;
            c.down.burstMaxMs = 450;
            c.down.burstWindows = c.fights;
        }).indistinguishable());
        list.add(new Scenario("everything: bursts, loss, jitter, freezes, tab-out", c -> {
            c.down.burstsPerSecond = 0.7;
            c.up.burstsPerSecond = 0.7;
            c.down.loss = 0.03;
            c.up.loss = 0.03;
            c.down.jitterMs = 60;
            c.up.jitterMs = 60;
            c.freezes = new long[][]{{15_000, 16_200}, {50_000, 50_700}};
            c.slowFrames = new long[][]{{70_000, 80_000}};
        }));
        return list;
    }

    static void lanTabbedOut(Config c, int fps) {
        c.fps = fps;
        c.steadyFrames = true;
        c.fights = new long[0][];
        c.down.baseMs = 0.2;
        c.up.baseMs = 0.2;
        c.down.jitterMs = 0.3;
        c.up.jitterMs = 0.3;
    }

    /** FakeLag that holds everything but the keep-alive answers, flushed every {@code ms} (Vape lets them through). */
    static void fakeLagPassingKeepAlives(Config c, long ms) {
        c.cheat = Cheat.BLINK;
        c.cheatMs = ms;
        c.blinkEveryMs = ms;
    }

    static List<Scenario> cheats() {
        List<Scenario> list = new ArrayList<>();
        for (long d : new long[]{100, 150, 250, 400}) {
            list.add(new Scenario("Backtrack " + d + " ms", c -> {
                c.cheat = Cheat.BACKTRACK;
                c.cheatMs = d;
            }));
        }
        list.add(new Scenario("Backtrack 100 ms on hit", c -> {
            c.cheat = Cheat.BACKTRACK_ON_HIT;
            c.cheatMs = 100;
        }));
        // Only C0F delayed, keep-alives pass (PingSpoofG), released on a timer or in the cheat's tick.
        // Under one tick it is caught only when it holds past a tick (a skipped frame): a frame-locked client waits as
        // long without one.
        for (long d : new long[]{40, 60, 100}) {
            for (boolean onTick : new boolean[]{false, true}) {
                Scenario t = new Scenario("transaction delay " + d + " ms" + (onTick ? " on tick" : ""), c -> {
                    c.cheat = Cheat.TRANSACTION_DELAY;
                    c.cheatMs = d;
                    c.cheatOnTick = onTick;
                });
                list.add(d < 50 ? t.notCaught() : t);
            }
        }
        for (long d : new long[]{100, 200, 300}) {
            Scenario f = new Scenario("FakeLag " + d + " ms", c -> {
                c.cheat = Cheat.FAKELAG;
                c.cheatMs = d;
            });
            list.add(d < 200 ? f.notCaught() : f);
        }
        list.add(new Scenario("FakeLag 300 ms, keep-alives pass", c -> fakeLagPassingKeepAlives(c, 300)));
        for (long d : new long[]{300, 600, 1500, 3000}) {
            // Slinky: everything held, keep-alive answers too.
            Scenario b = new Scenario("Blink " + d + " ms, all held", c -> {
                c.cheat = Cheat.BLINK;
                c.cheatMs = d;
                c.blinkHoldsKeepAlives = true;
            });
            list.add(d < 1000 ? b.notCaught() : b);
            // Vape: keep-alive answers pass, the proof BlinkB needs.
            list.add(new Scenario("Blink " + d + " ms, keep-alives pass", c -> {
                c.cheat = Cheat.BLINK;
                c.cheatMs = d;
            }));
        }
        list.add(new Scenario("Backtrack 200 ms on bad wifi", c -> {
            c.cheat = Cheat.BACKTRACK;
            c.cheatMs = 200;
            c.down.burstsPerSecond = 0.5;
            c.up.burstsPerSecond = 0.5;
        }));
        return list;
    }

    @Test
    void debug() {
        String name = System.getProperty("sim.debug");
        if (name == null) {
            return;
        }
        List<Scenario> all = new ArrayList<>(legit());
        all.addAll(cheats());
        for (Scenario s : all) {
            if (s.name.startsWith(name)) {
                Config c = s.config(Long.getLong("sim.seed", 1));
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                LagChecks lag = new LagChecks(CheckConfig::defaults, v -> System.out.println("V " + v));
                ctx.addListeners(lag);
                new NetworkSimulation(c, ctx).run();
            }
        }
    }

    /**
     * A frame-locked client below ~16 fps answers in pulses like a FakeLag; a FakeLag that lets the keep-alives through
     * fails.
     */
    @Test
    void fakeLagIsToldFromLowFps() {
        for (int fps : new int[]{2, 4}) {
            for (int seed = 1; seed <= SEEDS; seed++) {
                Config c = new Config();
                c.seed = seed;
                lanTabbedOut(c, fps);
                Map<CheckType, Integer> failed = run(c);
                assertNull(failed.get(CheckType.FAKELAG_A), fps + " fps, seed " + seed);
                assertNull(failed.get(CheckType.FAKELAG_C), fps + " fps, seed " + seed);
            }
        }
        for (int seed = 1; seed <= SEEDS; seed++) {
            Config c = new Config();
            c.seed = seed;
            fakeLagPassingKeepAlives(c, 300);
            Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
            run(c, confirmed);
            assertFalse(confirmed.isEmpty(), "FakeLag 300 ms passing keep-alives, seed " + seed);
        }
    }

    /** Five minutes with seven fights. */
    static void longFights(Config c) {
        c.durationMs = 300_000;
        c.fights = new long[][]{{30_000, 50_000}, {65_000, 90_000}, {105_000, 125_000}, {145_000, 170_000},
                {185_000, 205_000}, {225_000, 250_000}, {265_000, 290_000}};
    }

    /** A PC that freezes for 110-300 ms every two seconds, but only in fights, does not hold its packets (#456). */
    @Test
    void frameHitchesInFightsAreNoFakeLag() {
        for (int protocol : new int[]{Protocols.V1_8, 754}) {
            for (int[] line : new int[][]{{10, 3}, {30, 10}, {10, 20}}) {
                for (int seed = 1; seed <= SEEDS; seed++) {
                    Config c = new Config();
                    c.seed = seed;
                    longFights(c);
                    c.protocol = protocol;
                    c.stepping = protocol != Protocols.V1_8;
                    c.down.baseMs = c.up.baseMs = line[0];
                    c.down.jitterMs = c.up.jitterMs = line[1];
                    c.longFramesPerSecond = 0.5D;
                    c.longFrameMinMs = 110;
                    c.longFrameMaxMs = 300;
                    assertNull(run(c).get(CheckType.FAKELAG_A), protocol + ", " + line[0] + " ms, seed " + seed);
                }
            }
        }
    }

    /** A line that loses packets both ways stalls a few times early in a fight by chance (#469). */
    @Test
    void lossyLinesAreNoFakeLag() {
        for (int[] line : new int[][]{{20, 35, 2, 1}, {10, 3, 1, 0}}) {
            Config c = new Config();
            c.seed = 39;
            longFights(c);
            c.down.baseMs = c.up.baseMs = line[0];
            c.down.jitterMs = c.up.jitterMs = line[1];
            c.down.loss = c.up.loss = line[2] / 100.0D;
            c.down.tcp = c.up.tcp = line[3] == 1;
            assertNull(run(c).get(CheckType.FAKELAG_A), line[0] + " ms, loss " + line[2] + " %");
        }
    }

    /** A line that pauses for the same time every six seconds (a Wi-Fi scan) does so in and out of fights (#509). */
    @Test
    void equalPausesAreNoBacktrack() {
        long[][] pauses = new long[50][];
        for (int i = 0; i < pauses.length; i++) {
            pauses[i] = new long[]{1_000 + i * 6_000L, 1_015 + i * 6_000L};
        }
        for (int pauseMs : new int[]{160, 220, 300}) {
            for (int seed = 1; seed <= 12; seed++) {
                Config c = new Config();
                c.seed = seed;
                longFights(c);
                c.down.baseMs = c.up.baseMs = 20;
                c.down.burstsPerSecond = 300;
                c.down.burstMinMs = c.down.burstMaxMs = pauseMs;
                c.down.burstWindows = pauses;
                assertNull(run(c).get(CheckType.BACKTRACK_A), pauseMs + " ms, seed " + seed);
            }
        }
    }

    /**
     * A stream on the same line holds the answers for the same time, chunk after chunk, but in calm play as often as in
     * fights.
     */
    @Test
    void aLineSharedWithAStreamIsNoBacktrack() {
        for (int ping : new int[]{20, 100}) {
            for (int depth : new int[]{80, 150}) {
                for (double saw : new double[]{0, 0.3}) {
                    for (int ramp : new int[]{25, 60}) {
                        for (int every : new int[]{2_000, 5_000}) {
                            for (long seed = 1; seed <= 4; seed++) {
                                Config c = longFight(seed, ping);
                                c.durationMs = 240_000;
                                c.fights = new long[][]{{40_000, 90_000}, {120_000, 180_000}, {200_000, 235_000}};
                                c.down.shareDepthMs = depth;
                                c.down.shareSaw = saw;
                                c.down.shareRampMs = ramp;
                                c.down.shareEveryMs = every;
                                c.down.shareOnMs = every == 2_000 ? 700 : 1_200;
                                Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                                run(c, confirmed);
                                assertEquals(null, confirmed.get(CheckType.BACKTRACK_A), depth + " ms every " + every
                                        + " ms at " + ping + " ms, saw " + saw + ", ramp " + ramp + ", seed " + seed);
                            }
                        }
                    }
                }
            }
        }
    }

    /** Holds that are longer than 16 attacks belong to the fight they began in. */
    @Test
    void aBacktrackThatOpensAgainAndAgainInLongFightsIsCaught() {
        for (int hold : new int[]{70, 100, 150, 230}) {
            for (long seed = 1; seed <= 4; seed++) {
                Config c = longFight(seed, 20);
                c.durationMs = 600_000;
                c.fights = new long[][]{{5_000, 185_000}, {215_000, 395_000}, {425_000, 595_000}};
                c.cheat = NetworkSimulation.Cheat.PULSE_BACKTRACK;
                c.cheatMs = hold;
                c.pulseEveryMs = 3_000;
                Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                run(c, confirmed);
                assertTrue(confirmed.getOrDefault(CheckType.BACKTRACK_A, 0) > 0, hold + " ms, seed " + seed);
            }
        }
    }

    static Config longFight(long seed, int ping) {
        Config c = new Config();
        c.seed = seed;
        c.clicker = NetworkSimulation.Clicker.HUMAN;
        c.down.baseMs = c.up.baseMs = ping / 2.0;
        c.down.jitterMs = c.up.jitterMs = 4;
        c.down.loss = 0.002;
        return c;
    }

    @Test
    void chanceOfHoldsIsThePoissonTail() {
        assertEquals(1.0D, Chance.poisson(0, 0.6D), 1e-12);
        assertEquals(1.0D - Math.exp(-0.6D), Chance.poisson(1, 0.6D), 1e-12);
        assertEquals(0.0231D, Chance.poisson(3, 0.6D), 1e-4);
        assertEquals(0.0318D, Chance.poisson(10, 5.0D), 1e-4);
    }

    /**
     * Slow frames while fighting: the frame rate drops (also with ticks that take 20 ms each), or six frames a second
     * take 45-100 ms (300 s, seven fights).
     */
    static List<Scenario> slowFights() {
        List<Scenario> list = new ArrayList<>();
        for (int fps : new int[]{25, 20, 16, 12, 10}) {
            for (int down : new int[]{5, 25, 45}) {
                for (int jitter : new int[]{5, 12, 20}) {
                    list.add(new Scenario("fights at " + fps + " fps, " + down + " ms down, jitter " + jitter, c -> {
                        c.fightFps = fps;
                        c.down.baseMs = down;
                        c.down.jitterMs = c.up.jitterMs = jitter;
                    }));
                }
            }
        }
        for (int fps : new int[]{16, 12, 10}) {
            for (int down : new int[]{5, 25, 45}) {
                list.add(new Scenario("fights at " + fps + " fps with 20 ms ticks, " + down + " ms down", c -> {
                    c.fightFps = fps;
                    c.tickCostMs = 20;
                    c.down.baseMs = down;
                    c.down.jitterMs = c.up.jitterMs = 8;
                }));
            }
        }
        for (int longest : new int[]{65, 100}) {
            for (int jitter : new int[]{5, 8}) {
                list.add(new Scenario("fights with frames up to " + longest + " ms, jitter " + jitter, c -> {
                    c.durationMs = 300_000;
                    c.fights = new long[][]{{20_000, 45_000}, {65_000, 90_000}, {105_000, 115_000}, {140_000, 170_000},
                            {190_000, 205_000}, {230_000, 260_000}, {275_000, 290_000}};
                    c.longFramesPerSecond = 6;
                    c.longFrameMinMs = longest == 65 ? 45 : 50;
                    c.longFrameMaxMs = longest;
                    c.down.jitterMs = c.up.jitterMs = jitter;
                }));
            }
        }
        return list;
    }

    /**
     * BacktrackA and slow frames (#131): an answer waits for the client's next frame, so a player whose game slows down
     * in fights answers up to a frame later there than out of them. No legit player may fail, whatever part of a tick
     * lies between the server's ticks and the client's.
     */
    @Test
    void backtrackATellsSlowFramesFromHeldPackets() {
        List<String> problems = new ArrayList<>();
        for (Scenario s : slowFights()) {
            for (int seed = 1; seed <= 2; seed++) {
                Integer failures = run(s.config(seed)).get(CheckType.BACKTRACK_A);
                if (failures != null) {
                    problems.add(s.name + ", seed " + seed + ": " + failures + " failures");
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " legit runs failed BacktrackA: " + problems);
    }

    /**
     * BacktrackA and lost packets: TCP sends one again a round trip after a later one was written, so on a line that
     * loses packets every loss holds the answers for the same time. That is no Backtrack with a fixed delay, whether the
     * server's packets leave one by one or a proxy sends each tick as one.
     */
    @Test
    void backtrackATellsLostPacketsFromHeldPackets() {
        List<String> problems = new ArrayList<>();
        for (boolean perTick : new boolean[]{false, true}) {
            for (int oneWay : new int[]{5, 15, 30}) {
                for (double loss : new double[]{0.01, 0.02}) {
                    for (int seed = 1; seed <= 4; seed++) {
                        Config c = new Config();
                        c.seed = seed;
                        c.fps = 144;
                        c.transactions = 3;
                        c.down.baseMs = c.up.baseMs = oneWay;
                        c.down.jitterMs = c.up.jitterMs = seed % 2 == 0 ? 3 : 8;
                        c.down.tcp = c.up.tcp = true;
                        c.down.oneSegment = c.up.oneSegment = perTick;
                        c.down.loss = loss;
                        Integer failures = run(c).get(CheckType.BACKTRACK_A);
                        if (failures != null) {
                            problems.add(2 * oneWay + " ms, " + 100 * loss + " % loss" + (perTick ? " per tick" : "")
                                    + ", seed " + seed + ": " + failures + " failures");
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " legit runs failed BacktrackA: " + problems);
    }

    /**
     * BlinkD and lost packets of a client that sends them again only after three later ones: every
     * loss stalls it for about as long, 210-280 ms at these round trips, whatever it sends a tick.
     */
    @Test
    void blinkDTellsLostPacketsFromBlinks() {
        List<String> problems = new ArrayList<>();
        for (boolean perTick : new boolean[]{false, true}) {
            for (int[] line : new int[][]{{20, 40}, {30, 10}, {35, 3}, {35, 10}}) {
                for (int seed = 1; seed <= 2; seed++) {
                    Config c = new Config();
                    c.seed = seed;
                    c.movingTarget = true;
                    c.down.baseMs = c.up.baseMs = line[0];
                    c.down.jitterMs = c.up.jitterMs = line[1];
                    c.down.tcp = c.up.tcp = true;
                    c.up.duplicatesOnly = true;
                    c.up.oneSegment = perTick;
                    c.down.loss = c.up.loss = 0.05;
                    c.durationMs = 300_000;
                    Integer failures = run(c).get(CheckType.BLINK_D);
                    if (failures != null) {
                        problems.add(2 * line[0] + " ms, jitter " + line[1] + (perTick ? ", per tick" : "") + ", seed "
                                + seed + ": " + failures + " failures");
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " legit runs failed BlinkD: " + problems);
    }

    /**
     * BacktrackA and a line whose ping only jumps, without a lost packet: when that alone holds answers for as long as a
     * cheat, the longest ones all lie near the top of the jitter and six in a row are often equally long. The first line
     * is the live test's "jitter" link (80 ms, +-35 ms each way), the others jump in one direction only.
     */
    @Test
    void backtrackATellsJitterFromHeldPackets() {
        List<String> problems = new ArrayList<>();
        for (int[] line : new int[][]{{5, 70, 70}, {20, 140, 3}, {20, 3, 140}}) {
            for (int fps : new int[]{60, 240}) {
                for (int seed = 1; seed <= 3; seed++) {
                    Config c = new Config();
                    c.seed = seed;
                    c.fps = fps;
                    c.fightFps = fps;
                    c.transactions = 3;
                    c.movingTarget = true;
                    c.down.baseMs = c.up.baseMs = line[0];
                    c.down.jitterMs = line[1];
                    c.up.jitterMs = line[2];
                    c.durationMs = 130_000;
                    c.fights = new long[][]{{10_000, 130_000}};
                    Integer failures = run(c).get(CheckType.BACKTRACK_A);
                    if (failures != null) {
                        problems.add("jitter " + line[1] + " / " + line[2] + " ms, " + fps + " fps, seed " + seed + ": "
                                + failures + " failures");
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " legit runs failed BacktrackA: " + problems);
    }

    /**
     * The other side of it: a Backtrack on a client that shows short frames is still caught when its holds are shorter
     * than a tick and end in the frame of one (nothing but the frames tells such a hold from a slow frame), and one that
     * outlasts the frame is caught at a low frame rate too.
     */
    @Test
    void backtrackACatchesShortHoldsAndSlowClients() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            for (int down : new int[]{5, 15, 25, 35, 45}) {
                for (int hold : new int[]{40, 50, 80}) {
                    Config c = smartBacktrack(seed, down, hold);
                    assertNotNull(run(c).get(CheckType.BACKTRACK_A),
                            "Smart Backtrack " + hold + " ms, " + down + " ms down, seed " + seed);
                }
                for (int fps : new int[]{20, 16}) {
                    Config c = smartBacktrack(seed, down, 150);
                    c.fightFps = fps;
                    assertNotNull(run(c).get(CheckType.BACKTRACK_A),
                            "Smart Backtrack 150 ms, fights at " + fps + " fps, " + down + " ms down, seed " + seed);
                }
            }
        }
    }

    private static Config smartBacktrack(long seed, int down, int holdMs) {
        Config c = new Config();
        c.seed = seed;
        c.movingTarget = true;
        c.down.baseMs = down;
        c.down.jitterMs = 5;
        c.up.jitterMs = 5;
        c.cheat = Cheat.SMART_BACKTRACK;
        c.cheatMs = holdMs;
        c.cheatMinMs = holdMs;
        return c;
    }

    @Test
    void matrix() {
        StringBuilder out = new StringBuilder();
        List<String> problems = new ArrayList<>();
        for (Scenario s : legit()) {
            Map<CheckType, Integer> total = new EnumMap<>(CheckType.class);
            Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
            for (int seed = 1; seed <= SEEDS; seed++) {
                run(s.config(seed), confirmed).forEach((k, v) -> total.merge(k, v, Integer::sum));
            }
            out.append(String.format("legit  %-55s %s confirmed %s%s%n", s.name, total, confirmed,
                    s.indistinguishable ? " (indistinguishable, not asserted)" : ""));
            if (!s.indistinguishable && !confirmed.isEmpty()) {
                problems.add("legit " + s.name + " confirmed " + confirmed);
            }
        }
        for (Scenario s : cheats()) {
            Map<CheckType, Integer> total = new EnumMap<>(CheckType.class);
            int caught = 0;
            for (int seed = 1; seed <= SEEDS; seed++) {
                Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                run(s.config(seed), confirmed).forEach((k, v) -> total.merge(k, v, Integer::sum));
                if (!confirmed.isEmpty()) {
                    caught++;
                }
            }
            out.append(String.format("cheat  %-55s confirmed in %d/%d %s%s%n", s.name, caught, SEEDS, total,
                    s.mustCatch ? "" : " (known miss)"));
            if (s.mustCatch && caught < SEEDS) {
                problems.add("cheat " + s.name + " confirmed in only " + caught + "/" + SEEDS);
            }
        }
        System.out.println(out);
        assertTrue(problems.isEmpty(), problems + "\n" + out);
    }
}
