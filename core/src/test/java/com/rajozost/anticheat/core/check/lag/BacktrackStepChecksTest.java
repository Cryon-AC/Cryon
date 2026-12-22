package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** BacktrackG over five minutes with seven fights: legit lines never fail, a small constant Backtrack always does. */
class BacktrackStepChecksTest {

    private static final long[] SEEDS = {1, 2, 3};

    private static BacktrackStepChecks run(long seed, double lineMs, Consumer<NetworkSimulation.Config> tweak) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.movingTarget = true;
        c.durationMs = 300_000;
        c.fights = new long[][]{{20_000, 45_000}, {65_000, 90_000}, {105_000, 115_000}, {140_000, 170_000},
                {190_000, 205_000}, {230_000, 260_000}, {275_000, 290_000}};
        c.down.baseMs = c.up.baseMs = lineMs / 2;
        tweak.accept(c);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        BacktrackStepChecks checks = new BacktrackStepChecks(CheckConfig::defaults, v -> {
            assertEquals(CheckType.BACKTRACK_G, v.check);
        });
        ctx.addListeners(checks);
        new NetworkSimulation(c, ctx).run();
        return checks;
    }

    private static void legit(String name, Consumer<NetworkSimulation.Config> tweak) {
        for (double line : new double[]{20, 80}) {
            for (long seed : SEEDS) {
                BacktrackStepChecks g = run(seed, line, tweak);
                assertEquals(0, g.failures(), name + " at " + line + " ms, seed " + seed + ": "
                        + g.steppedFights() + " of " + g.judgedFights() + " fights stepped");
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
                        c.frameJitter = 0.08;
                        c.down.baseMs += phase;
                    });
                }
            }
        }
    }

    /** At 15 fps all the time the calm seconds wait on the frames too; in fights only, the big step still counts. */
    @Test
    void aLowFrameRateDoesNotHideTheBacktrack() {
        for (long seed : SEEDS) {
            BacktrackStepChecks always = run(seed, 20, c -> {
                c.fps = 15;
                c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                c.cheatMs = 30;
            });
            assertTrue(always.failures() > 0, "15 fps, seed " + seed + ": " + always.steppedFights() + " stepped");
            BacktrackStepChecks inFights = run(seed, 20, c -> {
                c.fps = 173;
                c.fightFps = 15;
                c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                c.cheatMs = 80;
            });
            assertTrue(inFights.failures() > 0, "15 fps in fights, seed " + seed);
        }
    }

    @Test
    void smallConstantBacktrackFailsEverySeed() {
        for (int ms : new int[]{20, 30, 50, 70, 100}) {
            for (long seed : SEEDS) {
                BacktrackStepChecks g = run(seed, 20, c -> {
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = ms;
                });
                assertTrue(g.failures() > 0, "Backtrack " + ms + " ms, seed " + seed + ": "
                        + g.steppedFights() + " of " + g.judgedFights() + " fights stepped");
                assertTrue(g.lastStepNanos() >= (ms - 10) * 1_000_000L, "step " + g.lastStepNanos() / 1e6 + " ms");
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
        for (long seed : SEEDS) {
            BacktrackStepChecks g = run(seed, 20, c -> {
                c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                c.cheatMs = 50;
                c.freezes = freezes(1_000);
            });
            assertTrue(g.failures() > 0, "seed " + seed + ": " + g.steppedFights() + " of " + g.judgedFights()
                    + " fights stepped, " + g.droppedAnswers() + " answers left out");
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

    @Test
    void oneFightIsNotEnough() {
        BacktrackStepChecks g = run(1, 20, c -> {
            c.durationMs = 120_000;
            c.fights = new long[][]{{20_000, 110_000}};
            c.cheat = NetworkSimulation.Cheat.BACKTRACK;
            c.cheatMs = 50;
        });
        assertEquals(0, g.failures());
    }

    /**
     * Review 2026-12-20: above an 80 ms floor G was off, so a constant delay that lifted the floor over it hid every
     * Backtrack from G. Now judged there too, with the step also beyond twice the calm seconds' spread.
     */
    @Test
    void highFloorLegitLinesNeverFail() {
        for (double line : new double[]{100, 150, 300}) {
            for (long seed : SEEDS) {
                for (int k = 0; k < 6; k++) {
                    final int v = k;
                    BacktrackStepChecks g = run(seed, line, c -> {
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
                    assertEquals(0, g.failures(), "variant " + v + " at " + line + " ms, seed " + seed + ": "
                            + g.steppedFights() + " of " + g.judgedFights() + " fights stepped");
                }
            }
        }
    }

    private static void quickClicks(NetworkSimulation.Config c, double jitterMs) {
        c.postTransaction = true;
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
            BacktrackStepChecks g = run(seed, 80, c -> quickClicks(c, 40));
            assertEquals(0, g.failures(), "seed " + seed + ": " + g.steppedFights() + " of " + g.judgedFights()
                    + " fights stepped");
        }
    }

    @Test
    void quickClicksDoNotHideTheBacktrack() {
        for (double line : new double[]{80, 190, 300}) {
            for (long seed : SEEDS) {
                BacktrackStepChecks g = run(seed, line, c -> {
                    quickClicks(c, 20);
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 25;
                });
                assertTrue(g.failures() > 0, "Backtrack 25 ms at " + line + " ms, seed " + seed + ": "
                        + g.steppedFights() + " of " + g.judgedFights() + " fights stepped");
            }
        }
    }

    @Test
    void highFloorBacktrackFails() {
        // At 300 ms only some seeds judge 3 fights in time (2 of 2 stepped on seed 2).
        for (double line : new double[]{100, 150}) {
            for (int ms : new int[]{30, 50}) {
                for (long seed : SEEDS) {
                    BacktrackStepChecks g = run(seed, line, c -> {
                        c.down.jitterMs = c.up.jitterMs = 10;
                        c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                        c.cheatMs = ms;
                    });
                    assertTrue(g.failures() > 0, "Backtrack " + ms + " ms at " + line + " ms, seed " + seed + ": "
                            + g.steppedFights() + " of " + g.judgedFights() + " fights stepped");
                }
            }
        }
    }
}
