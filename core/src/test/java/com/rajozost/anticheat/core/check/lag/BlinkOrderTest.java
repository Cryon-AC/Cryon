package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.sim.SimSocket;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Blinks and frozen games told apart by the order of the client's packets (BlinkB, BlinkH), and what BlinkD and F leave. */
class BlinkOrderTest {

    private static LagChecks run(int seed, int pingMs, Consumer<Config> setup) {
        Config c = new Config();
        c.seed = seed;
        c.socket = new SimSocket();
        c.movingTarget = true;
        c.down.baseMs = c.up.baseMs = pingMs / 2.0D;
        setup.accept(c);
        PlayerContext player = new PlayerContext(new UUID(1, seed), "alfa");
        LagChecks checks = new LagChecks(CheckConfig::defaults, v -> { });
        player.addListeners(checks);
        new NetworkSimulation(c, player).run();
        return checks;
    }

    private static long[][] every(long everyMs, long lengthMs) {
        List<long[]> windows = new ArrayList<>();
        for (long t = 4_000; t < 115_000; t += everyMs) {
            windows.add(new long[]{t, t + lengthMs});
        }
        return windows.toArray(new long[0][]);
    }

    /** A game that stands still in the middle of a tick writes that tick, then every answer, then the ticks it owes. */
    @Test
    void aFreezeInTheMiddleOfATickIsNoBlink() {
        Map<String, Consumer<Config>> clients = new LinkedHashMap<>();
        clients.put("1.8.9, 8 fps", c -> c.fps = 8);
        clients.put("1.8.9, 15 fps", c -> c.fps = 15);
        clients.put("1.8.9, 60 fps", c -> c.fps = 60);
        for (int tickMs : new int[]{7, 14}) {
            // Ten ticks to catch up take a tick's time or two, and those come right behind them.
            clients.put("1.8.9, 60 fps, " + tickMs + " ms a tick", c -> {
                c.fps = 60;
                c.tickCostMs = tickMs;
                c.fights = new long[][]{{0, 120_000}};
            });
        }
        clients.put("1.7", c -> {
            c.v17 = true;
            c.fps = 12;
        });
        clients.put("1.12", c -> {
            c.protocol = 340;
            c.stepping = true;
            c.idleShare = 0.5D;
            c.fps = 12;
        });
        clients.put("1.21.4", c -> {
            c.protocol = 769;
            c.stepping = true;
            c.idleShare = 0.5D;
            c.fps = 12;
        });
        List<String> problems = new ArrayList<>();
        clients.forEach((name, client) -> {
            for (int pingMs : new int[]{20, 70, 150}) {
                for (long freezeMs : new long[]{160, 300, 700, 900}) {
                    LagChecks checks = run(3, pingMs, client.andThen(c -> c.tickFreezes = every(2_500, freezeMs)));
                    for (CheckType rule : new CheckType[]{CheckType.BLINK_B, CheckType.BLINK_F, CheckType.BLINK_H}) {
                        if (checks.failures(rule) > 0) {
                            problems.add(name + ", " + pingMs + " ms, stands " + freezeMs + ": " + rule + " "
                                    + checks.failures(rule));
                        }
                    }
                }
            }
        });
        assertTrue(problems.isEmpty(), problems.toString());
    }

    /**
     * A stop of the whole computer (a garbage collection, too much to do), in a tick or between two frames: its kernel has
     * every packet, and the next frame begins while the network thread has read only some of them, or none.
     */
    @Test
    void aStopOfTheWholeComputerIsNoBlink() {
        List<String> problems = new ArrayList<>();
        for (int protocol : new int[]{47, 340, 769}) {
            for (int pingMs : new int[]{4, 20, 70, 150}) {
                for (long stopMs : new long[]{160, 250, 400, 700}) {
                    for (boolean inTick : new boolean[]{true, false}) {
                        LagChecks checks = run(1, pingMs, c -> {
                            c.protocol = protocol;
                            c.stepping = protocol > 47;
                            c.fps = 60;
                            c.tickFreezes = inTick ? every(1_500, stopMs) : c.tickFreezes;
                            c.freezes = inTick ? c.freezes : every(1_500, stopMs);
                            c.freezesReader = true;
                        });
                        for (CheckType rule : new CheckType[]{CheckType.BLINK_B, CheckType.BLINK_E, CheckType.BLINK_F,
                                CheckType.BLINK_G, CheckType.BLINK_H, CheckType.BACKTRACK_H}) {
                            if (checks.failures(rule) > 0) {
                                problems.add(protocol + ", " + pingMs + " ms, stops " + stopMs + ", in a tick " + inTick
                                        + ": " + rule + " " + checks.failures(rule));
                            }
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.toString());
    }

    /** An idle 1.9+ client writes no ticks and answers on; a freeze after that ends in a burst of ticks. */
    @Test
    void anIdleClientThatFreezesIsNoBlink() {
        for (int seed = 1; seed <= 12; seed++) {
            LagChecks checks = run(seed, 20 + 12 * seed, c -> {
                c.protocol = 340;
                c.stepping = true;
                c.idleShare = 0.7D;
                c.freezes = every(1_700, 350);
                c.tickFreezes = every(2_300, 250);
            });
            assertEquals(0, checks.failures(CheckType.BLINK_B), "seed " + seed);
        }
    }

    /** The keep-alives pass, and the transactions wait with the ticks. */
    @Test
    void aBlinkOfFourTicksIsProvenByAKeepAlive() {
        for (int pingMs : new int[]{20, 70}) {
            assertConfirmed(CheckType.BLINK_B, pingMs, 200, c -> { });
        }
    }

    /** LiquidBounce, Rise: the answers to transactions pass too, so only the game that goes on proves it. */
    @Test
    void aBlinkThatHoldsOnlyItsTicksIsProvenByItsOwnAnswers() {
        assertConfirmed(CheckType.BLINK_B, 20, 200, c -> c.blinkPassesAnswers = true);
        assertConfirmed(CheckType.BLINK_B, 70, 250, c -> c.blinkPassesAnswers = true);
        assertConfirmed(CheckType.BLINK_B, 150, 300, c -> c.blinkPassesAnswers = true);
        assertConfirmed(CheckType.BLINK_B, 150, 600, c -> c.blinkPassesAnswers = true);
    }

    private static void assertConfirmed(CheckType rule, int pingMs, long holdMs, Consumer<Config> setup) {
        for (int seed = 1; seed <= 3; seed++) {
            LagChecks checks = run(seed, pingMs, setup.andThen(c -> {
                c.cheat = Cheat.BLINK;
                c.cheatMs = holdMs;
            }));
            assertTrue(checks.violations(rule) >= 5, pingMs + " ms, held " + holdMs + ", seed " + seed + ": "
                    + checks.violations(rule));
        }
    }

    /** A line that loses one packet in 22 repeats the length of a loss. */
    @Test
    void repeatedLossesAreNotConfirmedAsEqualBlinks() {
        for (int seed : new int[]{21, 57}) {
            LagChecks checks = run(seed, 8, c -> {
                c.socket = null;
                c.durationMs = 600_000;
                c.down.jitterMs = c.up.jitterMs = 3;
                c.down.loss = c.up.loss = 0.045D;
            });
            assertEquals(0, checks.violations(CheckType.BLINK_D), "seed " + seed);
        }
    }
}
