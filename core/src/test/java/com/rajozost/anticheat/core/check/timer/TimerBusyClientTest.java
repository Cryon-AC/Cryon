package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Clients whose computer is busy, with chunks or with their ticks, run neither a fast nor a slow timer. */
class TimerBusyClientTest {

    private static final int NEWEST = Protocols.V1_21_11;
    private static final int[] CLIENTS = {Protocols.V1_7_6, Protocols.V1_8, NEWEST};

    /** What a client did: failures of both checks, and the seconds from 40 s on to the first confirmed one (or -1). */
    private static final class Result {
        long fast;
        long slow;
        double caughtAfter = -1;
    }

    private static Result run(int protocol, TimerSimulation.Profile p, long seed, double speed, double seconds) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "busy");
        if (protocol == NEWEST) {
            ctx.serverVersion(0, protocol);
            ctx.clientTickEnd(0);
        }
        ctx.clientVersion(0, protocol);
        Result r = new Result();
        long[] now = {0};
        ctx.addListeners((PlayerContext.TransactionListener) (player, sequence, rtt, nanos) -> now[0] = nanos);
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> {
            if (v.confirmed && r.caughtAfter < 0) {
                r.caughtAfter = now[0] / 1e9 - 40;
            }
        });
        ctx.addListeners(timer);
        new TimerSimulation(p.client(protocol), seed).run(seconds * 1000, speed, 40_000, ctx);
        r.fast = timer.failures(CheckType.TIMER_A);
        r.slow = timer.failures(CheckType.TIMER_B);
        return r;
    }

    /**
     * A row of chunks as the player runs. 1.7 handles packets in its ticks and 1.14+ handles what comes meanwhile too, so
     * their answers prove a time that the ticks after them still have to make up for.
     */
    @Test
    void loadingChunksIsNotAFastTimer() {
        double[][] loads = {{0.2, 10, 3}, {0.2, 20, 5}, {0.2, 20, 10}, {1, 20, 5}};
        for (int protocol : CLIENTS) {
            for (double ping : new double[]{5, 60}) {
                for (double[] load : loads) {
                    long failed = LongStream.range(0, 6).parallel().map(seed -> {
                        TimerSimulation.Profile p = new TimerSimulation.Profile();
                        p.pingMs = ping;
                        p.jitterMs = 3;
                        p.fps = seed % 2 == 0 ? 60 : 200;
                        p.loadsPerSecond = load[0];
                        p.loadPackets = (int) load[1];
                        p.loadMs = load[2];
                        p.tickMs = 2;
                        Result r = run(protocol, p, seed, 1.0D, 120);
                        return r.fast + r.slow;
                    }).sum();
                    assertEquals(0, failed, protocol + " at " + ping + " ms, " + load[1] + " chunks of " + load[2] + " ms");
                }
            }
        }
    }

    /** The same for 1.14-1.21 clients that say nothing in a tick in which nothing changed. */
    @Test
    void loadingChunksBetweenIdleTicksIsNotAFastTimer() {
        for (int protocol : new int[]{Protocols.V1_14, Protocols.V1_21}) {
            for (double ms : new double[]{5, 10}) {
                long failed = LongStream.range(0, 6).parallel().map(seed -> {
                    ModernTimerSimulation.Config c = new ModernTimerSimulation.Config();
                    c.protocol = protocol;
                    c.fps = seed % 2 == 0 ? 60 : 200;
                    c.loadPerSecond = 0.5D;
                    c.loadMs = ms;
                    c.tickMs = 2;
                    return ModernTimerSimulation.run(c, seed + 1).failed();
                }).sum();
                assertEquals(0, failed, protocol + ", chunks of " + ms + " ms");
            }
        }
    }

    /**
     * For up to 3 s now and then a tick takes over 50 ms on average: the client runs ten in a frame of over 0.5 s and
     * loses the rest, up to 1.12.1 all of them after a frame of over 1 s.
     */
    @Test
    void longTicksAreNotASlowTimer() {
        for (int protocol : new int[]{Protocols.V1_8, NEWEST}) {
            for (double ms : new double[]{60, 80}) {
                long failed = LongStream.range(0, 16).parallel().map(seed -> {
                    TimerSimulation.Profile p = new TimerSimulation.Profile();
                    p.pingMs = 5 + 30 * (seed % 4);
                    p.jitterMs = 3;
                    p.fps = seed % 2 == 0 ? 60 : 30;
                    p.tickMs = 5;
                    p.busyPerSecond = 0.02D;
                    p.busyTickMs = ms;
                    Result r = run(protocol, p, seed, 1.0D, 150);
                    return r.fast + r.slow;
                }).sum();
                assertEquals(0, failed, protocol + ", ticks of " + ms + " ms");
            }
        }
    }

    /**
     * A slow timer that answers only every ten ticks looks like such a client. Its frames are waited for a few seconds in
     * all, not for good.
     */
    @Test
    void answersInBatchesDoNotHideASlowTimer() {
        // {speed, confirmed within s}
        double[][] cheats = {{0.95D, 20}, {0.9D, 11}, {0.8D, 10}, {0.5D, 18}};
        for (int protocol : new int[]{Protocols.V1_8, NEWEST}) {
            for (double batch : new double[]{400, 600, 1000}) {
                for (double[] cheat : cheats) {
                    for (long seed = 1; seed <= 3; seed++) {
                        TimerSimulation.Profile p = new TimerSimulation.Profile();
                        p.pingMs = 40;
                        p.jitterMs = 3;
                        p.fps = 100;
                        List<double[]> held = new ArrayList<>();
                        for (double at = 40_000; at < 70_000; at += 50) {
                            held.add(new double[]{at, at + 50, batch - 50 - (at - 40_000) % batch});
                        }
                        p.downlinkExtra = held.toArray(new double[0][]);
                        double after = run(protocol, p, seed, cheat[0], 70).caughtAfter;
                        assertTrue(after >= 0 && after <= cheat[1], protocol + ", answers every " + batch + " ms, speed "
                                + cheat[0] + ": confirmed after " + after + " s");
                    }
                }
            }
        }
    }
}
