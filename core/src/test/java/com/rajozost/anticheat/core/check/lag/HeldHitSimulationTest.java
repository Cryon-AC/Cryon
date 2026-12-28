package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.sim.SimSocket;
import com.rajozost.anticheat.core.version.Protocols;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** {@link LagChecks#heldHit} on every attack of simulated fights: which ones the server would refuse. */
class HeldHitSimulationTest {

    private static final int[] PINGS = {20, 70, 150};
    private static final long MS = 1_000_000L;

    /** Of the attacks in a silence of 200 ms or in the burst that ends it: all, and refused. And refused elsewhere. */
    private static int[] run(int ping, Consumer<Config> setup) {
        Config c = new Config();
        c.seed = 3;
        c.socket = new SimSocket();
        c.movingTarget = true;
        c.down.baseMs = c.up.baseMs = ping / 2.0D;
        setup.accept(c);
        PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
        LagChecks checks = new LagChecks(CheckConfig::defaults, v -> { });
        player.addListeners(checks);
        int[] hits = new int[3];
        long[] lastTick = {Long.MIN_VALUE / 2};
        boolean[] burst = new boolean[1];
        new NetworkSimulation(c, (ConnectionEvents) Proxy.newProxyInstance(HeldHitSimulationTest.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    Object result;
                    try {
                        result = method.invoke(player, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                    if (method.getName().equals("clientAttack")) {
                        long now = (Long) args[0];
                        boolean after = burst[0] || now - lastTick[0] >= 200 * MS;
                        boolean refused = checks.heldHit(player, now);
                        hits[0] += after ? 1 : 0;
                        hits[1] += after && refused ? 1 : 0;
                        hits[2] += !after && refused ? 1 : 0;
                    } else if (method.getName().equals("clientFlying")) {
                        long now = (Long) args[0];
                        burst[0] = now - lastTick[0] >= 200 * MS || burst[0] && now - lastTick[0] <= 20 * MS;
                        lastTick[0] = now;
                    }
                    return result;
                })).run();
        return hits;
    }

    private static long[][] every(long everyMs, long lengthMs) {
        List<long[]> windows = new ArrayList<>();
        for (long t = 7_000; t < 118_000; t += everyMs) {
            windows.add(new long[]{t, t + lengthMs});
        }
        return windows.toArray(new long[0][]);
    }

    private static Map<String, Consumer<Config>> legit() {
        Map<String, Consumer<Config>> players = new LinkedHashMap<>();
        for (int fps : new int[]{8, 15, 60}) {
            // Over a second Minecraft.Timer forgets the time: the frame after it answers and runs no tick.
            for (long length : new long[]{250, 400, 700, 1_100, 1_500}) {
                String name = fps + " fps, stands still for " + length + " ms ";
                players.put(name + "between frames", c -> {
                    c.fps = fps;
                    c.freezes = every(2_500, length);
                });
                players.put(name + "in the middle of a tick", c -> {
                    c.fps = fps;
                    c.tickFreezes = every(2_500, length);
                });
                players.put(name + "anywhere", c -> {
                    c.fps = fps;
                    c.tickFreezes = every(2_500, length);
                    c.freezes = every(1_900, length);
                });
            }
        }
        players.put("3 % loss", c -> {
            c.down.loss = c.up.loss = 0.03D;
            c.down.jitterMs = c.up.jitterMs = 25;
        });
        players.put("Wi-Fi", c -> c.down.burstsPerSecond = c.up.burstsPerSecond = 0.7D);
        players.put("slow computer", c -> {
            c.tickCostMs = 48;
            c.tickSendShare = 0.9D;
            c.drawsAfterTicks = true;
            c.fps = 30;
            c.tickFreezes = every(3_100, 300);
        });
        players.put("stands still and moves on", c -> {
            c.stepping = true;
            c.idleShare = 0.7D;
            c.freezes = every(1_700, 350);
            c.tickFreezes = every(2_300, 250);
        });
        return players;
    }

    @Test
    void playersWhoseGameStandsStillKeepTheirHits() {
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_12}) {
            int[] all = new int[1];
            legit().forEach((name, setup) -> {
                for (int ping : PINGS) {
                    int[] hits = run(ping, setup.andThen(c -> c.protocol = protocol));
                    String where = name + ", " + ping + " ms, protocol " + protocol;
                    assertEquals(0, hits[1], where);
                    assertEquals(0, hits[2], where);
                    all[0] += hits[0];
                }
            });
            assertTrue(all[0] > 2_000, "only " + all[0] + " attacks after a silence");
        }
    }

    /** Everything held (the kernel is the proof), keep-alive answers let through, or every answer. */
    @Test
    void hitsHeldInABlinkAreRefused() {
        List<Consumer<Config>> holds = Arrays.asList(c -> c.blinkHoldsKeepAlives = true, c -> { },
                c -> c.blinkPassesAnswers = true);
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_12}) {
            for (Consumer<Config> hold : holds) {
                if (protocol != Protocols.V1_8 && holds.indexOf(hold) == 2) {
                    continue; // From 1.9 on a player who stands still writes no ticks either, and answers on.
                }
                for (int ping : PINGS) {
                    for (long length : new long[]{300, 400, 1_000}) {
                        int[] hits = run(ping, hold.andThen(c -> {
                            c.protocol = protocol;
                            c.cheat = Cheat.BLINK;
                            c.cheatMs = length;
                            c.blinkEveryMs = length + 1_000;
                        }));
                        String where = length + " ms, hold " + holds.indexOf(hold) + ", " + ping + " ms, protocol "
                                + protocol + ": " + hits[1] + " of " + hits[0];
                        assertTrue(hits[0] > 50 && hits[1] >= hits[0] * (length < 400 ? 0.5D : 0.75D), where);
                        assertEquals(0, hits[2], where);
                    }
                }
            }
        }
    }

    /** 1.7 answers keep-alives on its network thread too, but its socket holds packets back by itself. */
    @Test
    void blinksOfA17ClientThatAnswersKeepAlivesAreRefused() {
        for (int ping : PINGS) {
            int[] hits = run(ping, c -> {
                c.v17 = true;
                c.cheat = Cheat.BLINK;
                c.cheatMs = 400;
                c.blinkEveryMs = 1_400;
            });
            assertTrue(hits[1] >= hits[0] * 0.8D, ping + " ms: " + hits[1] + " of " + hits[0]);
            int[] legit = run(ping, c -> {
                c.v17 = true;
                c.tickFreezes = every(2_500, 400);
            });
            assertEquals(0, legit[1] + legit[2], ping + " ms");
        }
    }
}
