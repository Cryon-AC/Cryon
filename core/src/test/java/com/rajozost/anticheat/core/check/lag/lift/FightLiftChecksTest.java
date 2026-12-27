package com.rajozost.anticheat.core.check.lag.lift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Five minutes with seven fights: legit lines never fail, a small constant Backtrack always does. */
class FightLiftChecksTest {

    private static final long[] SEEDS = {1, 2, 3};

    /** The client: its release, and how much of a fight it stands still with its mouse still. */
    private enum Client {
        V1_8(Protocols.V1_8, 0.0D),
        V1_12(340, 0.3D),
        V1_12_STILL(340, 0.95D),
        V1_21_11_STILL(774, 0.95D);

        final int protocol;
        final double still;

        Client(int protocol, double still) {
            this.protocol = protocol;
            this.still = still;
        }

        void configure(NetworkSimulation.Config c) {
            if (protocol != Protocols.V1_8) {
                c.protocol = protocol;
                c.tickEnd = Protocols.sendsTickEnd(protocol);
                c.stepping = true;
                c.restsAim = true;
                c.fightIdleShare = still;
            }
        }
    }

    private static long failures(FightLiftChecks checks) {
        return checks.failures(CheckType.BACKTRACK_I) + checks.failures(CheckType.FAKELAG_E);
    }

    private static FightLiftChecks run(Client client, long seed, double lineMs,
                                           Consumer<NetworkSimulation.Config> tweak) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.movingTarget = true;
        c.durationMs = 300_000;
        c.fights = new long[][]{{20_000, 45_000}, {65_000, 90_000}, {105_000, 115_000}, {140_000, 170_000},
                {190_000, 205_000}, {230_000, 260_000}, {275_000, 290_000}};
        c.down.baseMs = c.up.baseMs = lineMs / 2;
        c.postTransaction = true; // as the plugin sends them: one before a tick's packets, one after
        client.configure(c);
        tweak.accept(c);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        FightLiftChecks checks = new FightLiftChecks(CheckConfig::defaults, v -> { });
        ctx.addListeners(checks);
        new NetworkSimulation(c, ctx).run();
        return checks;
    }

    private static void legit(String name, Consumer<NetworkSimulation.Config> tweak) {
        for (Client client : Client.values()) {
            for (double line : new double[]{20, 80}) {
                for (long seed : SEEDS) {
                    FightLiftChecks g = run(client, seed, line, tweak);
                    assertEquals(0, failures(g), client + ", " + name + " at " + line + " ms, seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    @Test
    void legitLinesNeverFail() {
        legit("clean", c -> { });
        legit("jitter 40", c -> c.down.jitterMs = c.up.jitterMs = 40);
        legit("2 % loss", c -> c.down.loss = c.up.loss = 0.02);
        legit("Wi-Fi bursts", c -> {
            c.down.burstsPerSecond = c.up.burstsPerSecond = 1;
            c.down.burstMaxMs = c.up.burstMaxMs = 500;
        });
        legit("15 fps", c -> c.fps = 15);
    }

    /** A fight that drops the frame rate under 20 fps: there even the fastest answer of a second waits on a frame. */
    @Test
    void aLowFrameRateOnlyInFightsNeverFails() {
        for (int fps : new int[]{10, 12, 15}) {
            for (boolean steady : new boolean[]{false, true}) {
                for (int phaseMs = 0; phaseMs < 16; phaseMs += 5) {
                    int phase = phaseMs;
                    legit(fps + (steady ? " fps steady" : " fps") + " in fights, phase " + phase, c -> {
                        c.fps = 173;
                        c.fightFps = fps;
                        c.steadyFrames = steady;
                        c.frameJitter = phase == 0 ? 0 : 0.08;
                        c.down.baseMs += phase;
                    });
                }
            }
        }
    }

    /** At 15 fps all the time the calm seconds wait on the frames too; in fights only, the big step still counts. */
    @Test
    void aLowFrameRateDoesNotHideTheBacktrack() {
        for (Client client : Client.values()) {
            for (long seed : SEEDS) {
                FightLiftChecks always = run(client, seed, 20, c -> {
                    c.fps = 15;
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 30;
                });
                assertTrue(failures(always) > 0, client + ", 15 fps, seed " + seed + ": " + always.evidence());
                FightLiftChecks inFights = run(client, seed, 20, c -> {
                    c.fps = 173;
                    c.fightFps = 15;
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 80;
                });
                assertTrue(failures(inFights) > 0, client + ", 15 fps in fights, seed " + seed + ": "
                        + inFights.evidence());
            }
        }
    }

    @Test
    void smallConstantBacktrackFailsEverySeed() {
        for (int ms : new int[]{20, 30, 50, 70, 100}) {
            for (Client client : Client.values()) {
                for (long seed : SEEDS) {
                    FightLiftChecks g = run(client, seed, 20, c -> {
                        c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                        c.cheatMs = ms;
                    });
                    assertTrue(failures(g) > 0, client + ", Backtrack " + ms + " ms, seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    /** A freeze of 160 ms every {@code everyMs}, all five minutes. */
    private static long[][] freezes(long everyMs) {
        long[][] f = new long[(int) (300_000 / everyMs)][];
        for (int i = 0; i < f.length; i++) {
            long at = 500 + i * everyMs;
            f[i] = new long[]{at, at + 160};
        }
        return f;
    }

    /**
     * Review 2026-12-20: a tick gap over 150 ms dropped the whole second, so a short freeze once a second kept every
     * fight below 3 seconds. Only the answers the freeze may have delayed are left out now.
     */
    @Test
    void aFreezeEverySecondDoesNotHideTheBacktrack() {
        for (Client client : Client.values()) {
            for (long seed : SEEDS) {
                FightLiftChecks g = run(client, seed, 20, c -> {
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 50;
                    c.freezes = freezes(1_000);
                });
                assertTrue(failures(g) > 0, client + ", seed " + seed + ": " + g.evidence());
            }
        }
    }

    @Test
    void legitFreezesNeverFail() {
        legit("freeze every second", c -> c.freezes = freezes(1_000));
        legit("freeze every 3 s", c -> c.freezes = freezes(3_000));
        legit("freeze every second at 15 fps", c -> {
            c.freezes = freezes(1_000);
            c.fps = 15;
        });
    }

    /** Review 2026-12-27: the same evidence failed with every fight, for up to 25 minutes after the last hold. */
    @Test
    void aPlayerThatStoppedFailsForItAtMostOnceMore() {
        long half = 600_000L;
        for (int ms : new int[]{20, 100}) {
            for (long seed : SEEDS) {
                NetworkSimulation.Config c = new NetworkSimulation.Config();
                c.seed = seed;
                c.movingTarget = true;
                c.durationMs = 2 * half;
                c.down.baseMs = c.up.baseMs = 20;
                c.down.jitterMs = c.up.jitterMs = 15;
                c.postTransaction = true;
                c.fights = new long[30][];
                for (int i = 0; i < c.fights.length; i++) {
                    c.fights[i] = new long[]{20_000L + i * 39_000L, 40_000L + i * 39_000L};
                }
                c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                c.cheatMs = ms;
                long[] played = {-1L, 0L};
                int[] failed = new int[2];
                FightLiftChecks checks = new FightLiftChecks(CheckConfig::defaults,
                        v -> failed[played[1] < half ? 0 : 1]++);
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                ctx.addTickListener((p, nanos) -> {
                    played[0] = played[0] < 0L ? nanos : played[0];
                    played[1] = (nanos - played[0]) / 1_000_000L;
                    c.cheatMs = played[1] < half ? ms : 0;
                });
                ctx.addListeners(checks);
                new NetworkSimulation(c, ctx).run();
                String what = ms + " ms, seed " + seed + ": " + failed[0] + " while it held, " + failed[1] + " after";
                assertTrue(failed[0] >= 2 && failed[0] <= 6, what);
                assertTrue(failed[1] <= 1, what);
            }
        }
    }

    @Test
    void oneFightIsNotEnough() {
        FightLiftChecks g = run(Client.V1_8, 1, 20, c -> {
            c.durationMs = 120_000;
            c.fights = new long[][]{{20_000, 110_000}};
            c.cheat = NetworkSimulation.Cheat.BACKTRACK;
            c.cheatMs = 50;
        });
        assertEquals(0, failures(g));
    }

    /**
     * Review 2026-12-20: above an 80 ms floor G was off, so a constant delay that lifted the floor over it hid every
     * Backtrack from G. Now judged there too, with the step also beyond the calm answers' own spread.
     */
    @Test
    void highFloorLegitLinesNeverFail() {
        for (double line : new double[]{100, 150, 300}) {
            for (Client client : Client.values()) {
                for (long seed : SEEDS) {
                    for (int k = 0; k < 6; k++) {
                        final int v = k;
                        FightLiftChecks g = run(client, seed, line, c -> {
                            if (v == 1) {
                                c.down.jitterMs = c.up.jitterMs = 40;
                            } else if (v == 2) {
                                c.down.jitterMs = c.up.jitterMs = 150;
                            } else if (v == 3) {
                                c.down.loss = c.up.loss = 0.03;
                            } else if (v == 4) {
                                c.down.burstsPerSecond = c.up.burstsPerSecond = 1;
                                c.down.burstMaxMs = c.up.burstMaxMs = 500;
                            } else if (v == 5) {
                                c.fps = 15;
                            }
                        });
                        assertEquals(0, failures(g), client + ", variant " + v + " at " + line + " ms, seed "
                                + seed + ": " + g.evidence());
                    }
                }
            }
        }
    }

    private static void quickClicks(NetworkSimulation.Config c, double jitterMs) {
        c.fps = 37;
        c.attackChance = 0.6;
        c.down.jitterMs = c.up.jitterMs = jitterMs;
    }

    /**
     * Fuzzer seed 251 (2026-12-22): with quick clicks and ping only a few answers of a second were sent after the newest
     * hit that had arrived. The fastest of those stands above the fastest of a calm second's 40 on a jittery line.
     */
    @Test
    void quickClicksOnAJitteryLineNeverFail() {
        for (long seed = 1; seed <= 60; seed++) {
            FightLiftChecks g = run(Client.V1_8, seed, 80, c -> quickClicks(c, 40));
            assertEquals(0, failures(g), "seed " + seed + ": " + g.evidence());
        }
    }

    @Test
    void quickClicksDoNotHideTheBacktrack() {
        for (double line : new double[]{80, 190, 300}) {
            for (long seed : SEEDS) {
                FightLiftChecks g = run(Client.V1_8, seed, line, c -> {
                    quickClicks(c, 20);
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 25;
                });
                assertTrue(failures(g) > 0, "Backtrack 25 ms at " + line + " ms, seed " + seed + ": "
                        + g.evidence());
            }
        }
    }

    /** Two hits a tick: those that a keep-alive was sent after must still be known when it is filed. */
    @Test
    void fortyHitsASecondDoNotHideTheBacktrack() {
        for (long seed : SEEDS) {
            FightLiftChecks g = run(Client.V1_8, seed, 80, c -> {
                c.clicker = NetworkSimulation.Clicker.FIXED;
                c.cpsMin = c.cpsMax = 40;
                c.fps = 25;
                c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                c.cheatMs = 25;
            });
            assertTrue(failures(g) > 0, "seed " + seed + ": " + g.evidence());
        }
    }

    @Test
    void highFloorBacktrackFails() {
        // At 300 ms only some seeds judge 3 fights in time (2 of 2 stepped on seed 2).
        for (double line : new double[]{100, 150}) {
            for (int ms : new int[]{30, 50}) {
                for (Client client : Client.values()) {
                    for (long seed : SEEDS) {
                        FightLiftChecks g = run(client, seed, line, c -> {
                            c.down.jitterMs = c.up.jitterMs = 10;
                            c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                            c.cheatMs = ms;
                        });
                        assertTrue(failures(g) > 0, client + ", Backtrack " + ms + " ms at " + line + " ms, seed "
                                + seed + ": " + g.evidence());
                    }
                }
            }
        }
    }

    /**
     * With hits closer together than the round trip only a few answers of a second count, and on a jittery line the
     * fastest of five is some 10 ms slower than the fastest of twenty: four of these seeds failed on 1.8.9.
     */
    @Test
    void fewAnswersOnAJitteryLineAreNoStep() {
        for (Client client : Client.values()) {
            for (long seed : new long[]{1, 10, 15, 20, 43, 46}) {
                for (int jitter : new int[]{40, 80}) {
                    FightLiftChecks g = run(client, seed, 150, c -> c.down.jitterMs = c.up.jitterMs = jitter);
                    assertEquals(0, failures(g), client + ", jitter " + jitter + ", seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    /**
     * 20 fps with uneven frames, and few hits in short fights: a live 1.8.9 bot (2026-12-22) failed, as the fastest of
     * the few answers sent right after a hit stood 11-16 ms above the fastest of a calm second's 40.
     */
    @Test
    void fewHitsAtTwentyFramesNeverFail() {
        for (Client client : Client.values()) {
            for (double line : new double[]{20, 60, 150}) {
                for (long seed = 1; seed <= 20; seed++) {
                    FightLiftChecks g = run(client, seed, line, fewHits(seed, 20));
                    assertEquals(0, failures(g), client + " at " + line + " ms, seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    @Test
    void fewHitsDoNotHideTheBacktrack() {
        for (Client client : Client.values()) {
            for (long seed : SEEDS) {
                Consumer<NetworkSimulation.Config> legit = fewHits(seed, 60);
                FightLiftChecks g = run(client, seed, 60, c -> {
                    legit.accept(c);
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 40;
                });
                assertTrue(failures(g) > 0, client + ", seed " + seed + ": " + g.evidence());
            }
        }
    }

    /** Holds that come and go within a fight, and a FakeLag whose flushes hold the answers too. */
    @Test
    void holdsThatComeAndGoFail() {
        for (NetworkSimulation.Cheat cheat : new NetworkSimulation.Cheat[]{NetworkSimulation.Cheat.SMART_BACKTRACK,
                NetworkSimulation.Cheat.PULSE_BACKTRACK, NetworkSimulation.Cheat.FAKELAG}) {
            for (Client client : new Client[]{Client.V1_8, Client.V1_12}) {
                for (long seed : SEEDS) {
                    FightLiftChecks g = run(client, seed, 20, c -> {
                        c.movingTarget = true;
                        c.cheat = cheat;
                        c.cheatMs = 100;
                    });
                    assertTrue(failures(g) > 0, client + ", " + cheat + ", seed " + seed + ": " + g.evidence());
                }
            }
        }
    }

    /** The live test's line: 150 ms, 15 ms jitter and 1 % loss each way (a legit 1.20.1 bot failed on it, #440). */
    private static Consumer<NetworkSimulation.Config> lossy(long seed, double chance) {
        Consumer<NetworkSimulation.Config> fights = fewHits(seed, 75);
        return c -> {
            fights.accept(c);
            c.attackChance = chance;
            c.down.jitterMs = c.up.jitterMs = 30;
        };
    }

    @Test
    void aLineThatLosesPacketsNeverFails() {
        for (Client client : Client.values()) {
            for (double chance : new double[]{0.1, 0.35}) {
                for (long seed = 1; seed <= 20; seed++) {
                    FightLiftChecks g = run(client, seed, 150, lossy(seed, chance));
                    assertEquals(0, failures(g), client + ", chance " + chance + ", seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    @Test
    void aLineThatLosesPacketsDoesNotHideTheBacktrack() {
        for (Client client : Client.values()) {
            for (long seed : SEEDS) {
                Consumer<NetworkSimulation.Config> line = lossy(seed, 0.35);
                FightLiftChecks g = run(client, seed, 150, c -> {
                    line.accept(c);
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 25;
                });
                assertTrue(failures(g) > 0, client + ", seed " + seed + ": " + g.evidence());
            }
        }
    }

    /** The frame rate drops from 173 to 22-40 fps in every fight: each answer waits longer for its frame, as the ticks do. */
    @Test
    void aFrameDropOnAJitteryLineNeverFails() {
        for (Client client : new Client[]{Client.V1_8, Client.V1_12}) {
            for (int fps : new int[]{22, 28, 40}) {
                for (long seed = 1; seed <= 10; seed++) {
                    FightLiftChecks g = run(client, seed, 80, c -> {
                        c.fps = 173;
                        c.fightFps = fps;
                        c.down.jitterMs = c.up.jitterMs = 15;
                    });
                    assertEquals(0, failures(g), client + ", " + fps + " fps, seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    /** A line whose ping moves up to 40 ms each way over a fight and back: a few fights stand above the calm before them. */
    @Test
    void aLineThatMovesOverAFightNeverFails() {
        for (Client client : Client.values()) {
            for (double drift : new double[]{10, 20, 40}) {
                for (long seed = 1; seed <= 12; seed++) {
                    FightLiftChecks g = run(client, seed, 60, c -> {
                        c.down.jitterMs = c.up.jitterMs = 10;
                        drift(c, drift, 40_000);
                    });
                    assertEquals(0, failures(g), client + ", " + drift + " ms, seed " + seed + ": " + g.evidence());
                }
            }
        }
    }

    @Test
    void aLineThatMovesDoesNotHideTheBacktrack() {
        for (Client client : Client.values()) {
            for (long seed : SEEDS) {
                FightLiftChecks g = run(client, seed, 60, c -> {
                    drift(c, 10, 15_000);
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 20;
                });
                assertTrue(failures(g) > 0, client + ", seed " + seed + ": " + g.evidence());
            }
        }
    }

    /** What it still holds after the fight is no line that moved. */
    @Test
    void aBacktrackThatHoldsOnAfterTheFightFails() {
        for (Client client : Client.values()) {
            for (long afterMs : new long[]{4_000, 8_000}) {
                for (long seed : SEEDS) {
                    FightLiftChecks g = run(client, seed, 60, c -> {
                        c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                        c.cheatMs = 20;
                        c.cheatAfterMs = afterMs;
                    });
                    assertTrue(failures(g) > 0, client + ", " + afterMs + " ms on, seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    /** A hold drawn anew every few seconds spreads the fights' blocks more than the calm ones. */
    @Test
    void aBacktrackWhoseHoldChangesFails() {
        for (Client client : Client.values()) {
            for (long everyMs : new long[]{2_000, 3_000, 8_000}) {
                for (long seed : SEEDS) {
                    FightLiftChecks g = run(client, seed, 60, c -> {
                        c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                        c.cheatMinMs = 20;
                        c.cheatMs = 80;
                        c.cheatRedrawMs = everyMs;
                    });
                    assertTrue(failures(g) > 0, client + ", every " + everyMs + " ms, seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    /** The last block of a short fight is mostly sent after it, when the Backtrack has let go: no reason for doubt. */
    @Test
    void aBacktrackInShortFightsFails() {
        long[][] fights = new long[25][];
        for (int i = 0; i < fights.length; i++) {
            fights[i] = new long[]{20_000 + i * 10_000L, 22_000 + i * 10_000L};
        }
        for (Client client : Client.values()) {
            for (long holdMs : new long[]{30, 100}) {
                for (long seed : SEEDS) {
                    FightLiftChecks g = run(client, seed, 60, c -> {
                        c.fights = fights;
                        c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                        c.cheatMs = holdMs;
                    });
                    assertTrue(failures(g) > 0, client + ", " + holdMs + " ms, seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    /** At 20 fps the answers of a whole fight can wait alike for their frame, longer than those of the calm play did. */
    @Test
    void framesAsLongAsATickNeverFail() {
        for (Client client : Client.values()) {
            for (long seed = 1; seed <= 60; seed++) {
                Consumer<NetworkSimulation.Config> line = fewHits(seed, 20);
                FightLiftChecks g = run(client, seed, 60, c -> {
                    line.accept(c);
                    c.frameJitter = 0.08;
                });
                assertEquals(0, failures(g), client + ", seed " + seed + ": " + g.evidence());
            }
        }
    }

    /** VSync holds a game too heavy for 30 fps at 20, in step with the server: the answers of a whole fight wait alike. */
    private static Consumer<NetworkSimulation.Config> fightsAt(int fps, double jitterMs) {
        return c -> {
            c.fps = 144;
            c.fightFps = fps;
            c.steadyFrames = fps == 20;
            c.down.jitterMs = c.up.jitterMs = jitterMs;
        };
    }

    @Test
    void aGameHeldAtTwentyFpsInFightsNeverFails() {
        for (Client client : Client.values()) {
            for (double jitterMs : new double[]{3, 30}) {
                for (long seed = 1; seed <= 20; seed++) {
                    FightLiftChecks g = run(client, seed, 80, fightsAt(20, jitterMs));
                    assertEquals(0, failures(g), client + ", jitter " + jitterMs + ", seed " + seed + ": "
                            + g.evidence());
                }
            }
        }
    }

    /** No keep-alive waits for a frame: when they come later too, a low frame rate does not explain the answers. */
    @Test
    void keepAlivesShowABacktrackBehindALowFrameRate() {
        for (int fps : new int[]{12, 15, 20}) {
            for (long seed = 1; seed <= 6; seed++) {
                Consumer<NetworkSimulation.Config> line = fightsAt(fps, 5);
                FightLiftChecks g = run(Client.V1_8, seed, 40, c -> {
                    line.accept(c);
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 20;
                });
                assertTrue(failures(g) > 0, fps + " fps, seed " + seed + ": " + g.evidence());
            }
        }
    }

    private static void drift(NetworkSimulation.Config c, double ms, long everyMs) {
        c.down.driftMs = c.up.driftMs = ms;
        c.down.driftEveryMs = c.up.driftEveryMs = everyMs;
    }

    private static Consumer<NetworkSimulation.Config> fewHits(long seed, int fps) {
        return c -> {
            c.fps = fps;
            c.frameJitter = 0.2;
            c.attackChance = 0.1;
            c.down.jitterMs = c.up.jitterMs = 5;
            c.down.loss = c.up.loss = 0.01;
            Random random = new Random(seed);
            List<long[]> fights = new ArrayList<>();
            for (long at = 15_000 + random.nextInt(5_000); at < 285_000; ) {
                long end = at + 3_000 + random.nextInt(9_000);
                fights.add(new long[]{at, end});
                at = end + 7_000 + random.nextInt(8_000);
            }
            c.fights = fights.toArray(new long[0][]);
        };
    }
}
