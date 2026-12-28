package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.sim.SimSocket;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BacktrackH and BlinkH on simulated lines, with what the server's kernel knows of them. */
class KernelLagSimulationTest {

    private static final int[] PINGS = {20, 70, 150};

    private static Config line(long seed, int ping, Consumer<Config> setup) {
        Config c = new Config();
        c.seed = seed;
        c.socket = new SimSocket();
        c.down.baseMs = c.up.baseMs = ping / 2.0D;
        setup.accept(c);
        return c;
    }

    private static LagChecks run(Config c) {
        PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
        LagChecks checks = new LagChecks(CheckConfig::defaults, v -> { });
        player.addListeners(checks);
        new NetworkSimulation(c, player).run();
        return checks;
    }

    private static void loss(Config c, double share) {
        c.down.loss = c.up.loss = share;
        c.down.tcp = c.up.tcp = true;
    }

    private static Map<String, Consumer<Config>> legit() {
        Map<String, Consumer<Config>> lines = new LinkedHashMap<>();
        lines.put("loss and jitter", c -> {
            c.down.loss = c.up.loss = 0.04;
            c.down.jitterMs = c.up.jitterMs = 30;
        });
        lines.put("loss, 25 fps", c -> {
            loss(c, 0.03);
            c.fps = 25;
        });
        lines.put("Wi-Fi", c -> c.down.burstsPerSecond = c.up.burstsPerSecond = 0.7);
        lines.put("a full uplink", c -> c.up.shareDepthMs = 120);
        lines.put("everything", c -> {
            c.down.loss = c.up.loss = 0.03;
            c.down.jitterMs = c.up.jitterMs = 60;
            c.down.burstsPerSecond = c.up.burstsPerSecond = 0.7;
            c.freezes = new long[][]{{15_000, 16_200}, {50_000, 50_700}};
            c.slowFrames = new long[][]{{70_000, 80_000}};
        });
        // A frame with a tick takes 40, 50 to 60 and 70 ms: at 50 to 60 the ticks alone in their frame are all late.
        for (int[] slow : new int[][]{{25, 15}, {36, 20}, {40, 14}, {44, 8}, {48, 2}, {52, 16}}) {
            lines.put(slow[0] + " ms per tick in fights, " + slow[1] + " ms to draw", c -> {
                c.tickCostMs = slow[0];
                c.tickSendShare = 0.9D;
                c.drawsAfterTicks = true;
                c.fps = 1_000.0D / slow[1];
                c.down.jitterMs = c.up.jitterMs = 20;
            });
        }
        return lines;
    }

    /** 1.7 gathers small packets in its socket (TCP_NODELAY off), which holds its own ticks and answers back. */
    @Test
    void legitLinesPass() {
        legit().forEach((name, setup) -> {
            for (int ping : PINGS) {
                for (boolean v17 : new boolean[]{false, true}) {
                    LagChecks checks = run(line(5, ping, setup.andThen(c -> c.v17 = v17)));
                    String where = name + ", " + ping + " ms, 1.7: " + v17;
                    assertEquals(0, checks.failures(CheckType.BACKTRACK_H), where);
                    assertEquals(0, checks.failures(CheckType.BLINK_H), where);
                }
            }
        });
    }

    @Test
    void heldPacketsInFightsFailBacktrackHAtAnyPing() {
        for (int ping : PINGS) {
            for (double lost : new double[]{0.0D, 0.03D}) {
                assertTrue(run(line(6, ping, c -> {
                    c.cheat = Cheat.BACKTRACK_ON_HIT;
                    c.cheatMs = lost > 0.0D ? 200 : 120;
                    if (lost > 0.0D) {
                        loss(c, lost);
                    }
                })).violations(CheckType.BACKTRACK_H) > 0, "after hits, " + ping + " ms, loss " + lost);
            }
            assertTrue(run(line(6, ping, c -> {
                c.cheat = Cheat.SMART_BACKTRACK;
                c.cheatMinMs = 100;
                c.cheatMs = 200;
                c.movingTarget = true;
            })).violations(CheckType.BACKTRACK_H) > 0, "smart, " + ping + " ms");
        }
    }

    /** One percent, which TimerB allows: it moves the client's clock a tick in five seconds. */
    @Test
    void aSlowTimerDoesNotHideHolds() {
        for (int ping : PINGS) {
            assertTrue(run(line(7, ping, c -> {
                c.cheat = Cheat.BACKTRACK_ON_HIT;
                c.cheatMs = 150;
                c.timerSpeed = 0.99D;
            })).violations(CheckType.BACKTRACK_H) > 0, ping + " ms");
        }
    }

    @Test
    void shortBlinksThatHoldEveryAnswerFailBlinkH() {
        for (int ping : PINGS) {
            for (double lost : new double[]{0.0D, 0.03D}) {
                LagChecks checks = run(line(8, ping, c -> {
                    c.cheat = Cheat.BLINK;
                    c.cheatMs = 400;
                    c.blinkHoldsKeepAlives = true;
                    if (lost > 0.0D) {
                        loss(c, lost);
                    }
                }));
                assertTrue(checks.violations(CheckType.BLINK_H) > 0, ping + " ms, loss " + lost);
            }
        }
    }

    /** A proxy or an accelerator acknowledges for the player, and what is lost or waits behind it is not the client's. */
    @Test
    void linesBehindAnotherMachinePass() {
        Map<String, Consumer<Config>> lines = new LinkedHashMap<>();
        lines.put("loss", c -> {
            loss(c, 0.03);
            c.down.jitterMs = c.up.jitterMs = 25;
        });
        lines.put("Wi-Fi", c -> {
            c.down.burstsPerSecond = c.up.burstsPerSecond = 0.5;
            c.down.jitterMs = c.up.jitterMs = 10;
        });
        lines.put("long bursts on the way down", c -> {
            c.down.burstsPerSecond = 0.8;
            c.down.burstMaxMs = 900;
        });
        lines.forEach((name, setup) -> {
            for (int behindMs : new int[]{5, 9, 13, 35, 60, 100}) {
                for (int seed = 1; seed <= 3; seed++) {
                    LagChecks checks = run(line(seed, behindMs + 10, setup.andThen(c -> c.socket.relayMs = 10)));
                    for (CheckType rule : new CheckType[]{CheckType.BACKTRACK_H, CheckType.BLINK_G, CheckType.BLINK_H}) {
                        assertEquals(0, checks.failures(rule), rule + ", " + name + ", " + behindMs + " ms, seed " + seed);
                    }
                }
            }
        });
    }

    /** After half a minute of it the machine acknowledges sooner than the game answers, but it did not before. */
    @Test
    void aLongHoldIsNotTakenForAnotherMachine() {
        for (int ping : PINGS) {
            LagChecks checks = run(line(6, ping, c -> {
                c.cheat = Cheat.BACKTRACK;
                c.cheatMs = 150;
                c.fights = new long[][]{{20_000, 115_000}};
                c.down.jitterMs = c.up.jitterMs = 5;
            }));
            assertTrue(checks.failures(CheckType.BACKTRACK_H) > 40, ping + " ms");
        }
    }

    @Test
    void withoutTheKernelNothingIsJudged() {
        LagChecks checks = run(line(6, 20, c -> {
            c.cheat = Cheat.BACKTRACK_ON_HIT;
            c.cheatMs = 200;
            c.socket = null;
        }));
        assertEquals(0, checks.combatHolds(CheckType.BACKTRACK_H));
        assertTrue(checks.violations(CheckType.BACKTRACK_A) > 0);
    }
}
