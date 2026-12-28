package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** FakeLagC in simulated fights: which frames left out an answer they had. */
class OvertakenAnswerTest {

    private static final int[] PINGS = {20, 70, 150};
    /** 1.7, 1.8 and 1.12. */
    private static final List<Consumer<Config>> CLIENTS =
            Arrays.asList(c -> c.v17 = true, c -> { }, c -> c.protocol = Protocols.V1_12);

    private static LagChecks run(int ping, Consumer<Config> setup) {
        Config c = new Config();
        c.seed = 3;
        c.down.baseMs = c.up.baseMs = ping / 2.0D;
        c.movingTarget = true;
        setup.accept(c);
        PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
        LagChecks checks = new LagChecks(CheckConfig::defaults, v -> { });
        player.addListeners(checks);
        new NetworkSimulation(c, player).run();
        return checks;
    }

    /** Up to ten ticks of 50 ms or more in one frame: the answers wait half a second behind them. */
    @Test
    void slowComputersPass() {
        for (Consumer<Config> client : CLIENTS) {
            for (int cost : new int[]{30, 48, 60, 90, 130}) {
                for (double fps : new double[]{15, 60}) {
                    for (int ping : PINGS) {
                        LagChecks checks = run(ping, client.andThen(c -> {
                            c.tickCostMs = cost;
                            c.tickSendShare = 0.9D;
                            c.drawsAfterTicks = true;
                            c.fps = fps;
                        }));
                        assertEquals(0, checks.failures(CheckType.FAKELAG_C),
                                "ticks of " + cost + " ms, " + fps + " fps, " + ping + " ms");
                    }
                }
            }
        }
    }

    @Test
    void lossAndBurstsPass() {
        for (Consumer<Config> client : CLIENTS) {
            for (int ping : PINGS) {
                LagChecks checks = run(ping, client.andThen(c -> {
                    c.down.loss = c.up.loss = 0.05D;
                    c.down.tcp = c.up.tcp = true;
                    c.down.jitterMs = c.up.jitterMs = 40;
                    c.down.burstsPerSecond = c.up.burstsPerSecond = 0.7D;
                }));
                assertEquals(0, checks.failures(CheckType.FAKELAG_C), ping + " ms");
            }
        }
    }

    @Test
    void holdsThatLetKeepAlivesThroughAreConfirmed() {
        for (Consumer<Config> client : CLIENTS) {
            for (int ping : PINGS) {
                for (double fps : new double[]{15, 60}) {
                    for (long length : new long[]{300, 500, 1_000}) {
                        LagChecks blink = run(ping, client.andThen(c -> {
                            c.cheat = Cheat.BLINK;
                            c.cheatMs = length;
                            c.fps = fps;
                        }));
                        assertTrue(blink.violations(CheckType.FAKELAG_C) > 0, length + " ms, " + ping + " ms ping, " + fps + " fps, client " + CLIENTS.indexOf(client));
                    }
                    LagChecks answers = run(ping, client.andThen(c -> {
                        c.cheat = Cheat.TRANSACTION_DELAY;
                        c.cheatMs = 200;
                        c.fps = fps;
                    }));
                    assertTrue(answers.violations(CheckType.FAKELAG_C) > 0, "answers held, " + ping + " ms ping");
                }
            }
        }
    }
}
