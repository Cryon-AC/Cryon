package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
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

    /** The first chest of a game: the real 1.21.11 client took 100 ms and more for its screen. */
    @Test
    void openingAScreenIsNotAFastTimer() {
        for (int protocol : CLIENTS) {
            for (double ping : new double[]{5, 60}) {
                long failed = LongStream.range(0, 8).parallel().map(seed -> {
                    TimerSimulation.Profile p = new TimerSimulation.Profile();
                    p.pingMs = ping;
                    p.jitterMs = 3;
                    p.fps = seed % 2 == 0 ? 20 : 100;
                    p.loadsPerSecond = 0.5D;
                    p.loadsWindows = true;
                    p.loadPackets = 1;
                    p.loadMs = 100;
                    p.tickMs = 2;
                    Result r = run(protocol, p, seed, 1.0D, 120);
                    return r.fast + r.slow;
                }).sum();
                assertEquals(0, failed, protocol + " at " + ping + " ms");
            }
        }
    }

    /**
     * The real 1.21.11 and 26.4.1 clients one to five seconds after their join: up to 149 ms went by between the clock of a
     * frame and its last packet, though none of them takes time later on, and TimerA failed once.
     */
    @Test
    void theFirstSecondsOfAGameAreNotAFastTimer() {
        for (int protocol : CLIENTS) {
            for (double ping : new double[]{5, 60}) {
                long failed = LongStream.range(0, 60).parallel().map(seed -> {
                    TimerSimulation.Profile p = new TimerSimulation.Profile();
                    p.pingMs = ping;
                    p.jitterMs = 3;
                    p.fps = 10 + 10 * (seed % 3);
                    p.loadsPerSecond = 1;
                    p.loadsUntold = true;
                    p.loadPackets = seed % 2 == 0 ? 1 : 3;
                    p.loadMs = seed % 2 == 0 ? 100 : 30; // up to 200
                    p.tickMs = 5;
                    Result r = run(protocol, p, seed, 1.0D, 9);
                    return r.fast + r.slow;
                }).sum();
                assertEquals(0, failed, protocol + " at " + ping + " ms");
            }
        }
    }

    /**
     * The real 1.21.11 client on a slow computer: in its first seconds a frame can take long at the packets, at a tick and
     * at the picture. The next one still runs the ticks that came due meanwhile.
     */
    @Test
    void aGameThatWarmsUpIsNotAFastTimer() {
        for (long seed = 0; seed < 400; seed++) {
            assertEquals(0, warmsUp(seed, 1.0D), "seed " + seed);
        }
        assertTrue(warmsUp(1, 1.1D) > 0);
    }

    /** Failures of TimerA in the first 16 s of a game, of which the first 9 have long frames. */
    private static long warmsUp(long seed, double speed) {
        Random random = new Random(seed);
        List<long[]> events = new ArrayList<>(); // {ms, 0 the server's transaction / 1 its answer / 2 a tick, id}
        for (int id = 1; id <= 320; id++) {
            events.add(new long[]{id * 50L, 0, -id});
        }
        double due = 10;
        long answered = 0;
        long last = 1_000;
        for (long begin = 1_000; begin < 16_000;) {
            due = Math.min(10, due + (begin - last) / 50.0D * speed);
            last = begin;
            boolean cold = begin < 10_000;
            long now = begin + 1;
            for (int work = begin == 1_000 ? 1_000 : 160; cold && random.nextInt(10) == 0; work /= 2) {
                answered = answers(events, answered, now);
                now += random.nextInt(work + 1);
            }
            answered = answers(events, answered, now);
            for (; due >= 1; due--) {
                now += cold && random.nextInt(10) == 0 ? random.nextInt(160) : 1;
                events.add(new long[]{now, 2, 0});
            }
            begin = Math.max(now + (cold && random.nextInt(10) == 0 ? random.nextInt(400) : 1), begin + 16);
        }
        events.sort(Comparator.comparingLong(e -> e[0]));
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "slow");
        ctx.serverVersion(0, NEWEST);
        ctx.clientTickEnd(0);
        ctx.clientVersion(0, NEWEST);
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addListeners(timer);
        for (long[] e : events) {
            long nanos = e[0] * 1_000_000L;
            if (e[1] == 0) {
                ctx.serverTransaction(nanos, 0, (short) e[2], false);
            } else if (e[1] == 1) {
                ctx.clientTransaction(nanos, 0, (short) e[2], true);
            } else {
                ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, true);
                ctx.clientTickDone(nanos);
            }
        }
        return timer.failures(CheckType.TIMER_A);
    }

    private static long answers(List<long[]> events, long answered, long now) {
        for (; (answered + 1) * 50 < now; answered++) {
            events.add(new long[]{now, 1, -answered - 1});
        }
        return answered;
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
     * loses the rest, up to 1.12.1 all of them after a frame of over 1 s. On a fast computer the tick after ten that catch
     * up comes before the next answer.
     */
    @Test
    void longTicksAreNotASlowTimer() {
        for (int protocol : CLIENTS) {
            for (double ms : new double[]{60, 80, 120}) {
                long failed = LongStream.range(0, 32).parallel().map(seed -> {
                    TimerSimulation.Profile p = new TimerSimulation.Profile();
                    p.pingMs = 5 + 30 * (seed % 4);
                    p.jitterMs = 3;
                    p.fps = seed % 2 == 0 ? 60 : 30;
                    p.tickMs = 5;
                    p.busyPerSecond = 0.05D;
                    p.busyTickMs = ms;
                    p.turning = seed % 3 * 0.45D;
                    p.walks = true;
                    Result r = run(protocol, p, seed, 1.0D, 150);
                    return r.slow + r.fast;
                }).sum();
                assertEquals(0, failed, protocol + ", ticks of " + ms + " ms");
            }
        }
    }

    /** The same all the time, whether the player looks around, walks or stands still. */
    @Test
    void aComputerThatIsAlwaysTooSlowHasNoTimer() {
        // {chance that a frame turns the view, walks}
        double[][] players = {{0.9D, 1}, {0.4D, 1}, {0.05D, 1}, {0, 1}, {0, 0}};
        for (int protocol : CLIENTS) {
            for (double ms : new double[]{45, 50, 60, 110}) {
                for (double[] player : players) {
                    long failed = LongStream.range(0, 6).parallel().map(seed -> {
                        TimerSimulation.Profile p = new TimerSimulation.Profile();
                        p.pingMs = 20 + 30 * (seed % 3);
                        p.jitterMs = 5;
                        p.packetLoss = seed % 2 * 0.01D;
                        p.tickMs = ms;
                        p.turning = player[0];
                        p.walks = player[1] > 0;
                        Result r = run(protocol, p, seed, 1.0D, 120);
                        return r.slow + r.fast;
                    }).sum();
                    assertEquals(0, failed, protocol + ", ticks of " + ms + " ms, turns " + player[0]);
                }
            }
        }
    }

    /** 1.7 answers in every tick, so TimerA waits for the view to show its frames; a rested one costs ten ticks. */
    @Test
    void aFastTimerOn17IsCaught() {
        // {speed, confirmed within s, the same for a player who never turns}
        double[][] cheats = {{1.02D, 20, 45}, {1.05D, 9, 18}, {1.2D, 2.5D, 5}, {2.0D, 0.8D, 1.5D}};
        for (double[] cheat : cheats) {
            for (long seed = 0; seed < 12; seed++) {
                TimerSimulation.Profile p = new TimerSimulation.Profile();
                p.pingMs = 20 + 30 * (seed % 3);
                p.jitterMs = 5;
                p.fps = seed % 4 < 2 ? 60 : 144;
                p.walks = true;
                p.turning = seed % 2 * 0.3D;
                double after = run(Protocols.V1_7_6, p, seed, cheat[0], 90).caughtAfter;
                assertTrue(after >= 0 && after <= cheat[p.turning > 0 ? 1 : 2], "speed " + cheat[0] + ", turns "
                        + p.turning + ": confirmed after " + after + " s");
            }
        }
    }

    /**
     * A slow timer whose answers come in batches is no busy client: at once when the view turns in between, and a few
     * seconds later when it rests, since its ticks between two answers are not ten.
     */
    @Test
    void answersInBatchesDoNotHideASlowTimer() {
        // {speed, confirmed within s, the same for a player who turns}
        double[][] cheats = {{0.95D, 20, 14}, {0.9D, 11, 7}, {0.8D, 10, 4}, {0.5D, 18, 3}};
        for (int protocol : new int[]{Protocols.V1_8, NEWEST}) {
            for (double batch : new double[]{400, 600, 1000}) {
                for (double[] cheat : cheats) {
                    for (long seed = 0; seed < 6; seed++) {
                        TimerSimulation.Profile p = new TimerSimulation.Profile();
                        p.pingMs = 40;
                        p.jitterMs = 3;
                        p.fps = 100;
                        p.walks = true;
                        p.turning = seed % 2 * 0.8D;
                        if (p.turning == 0 && batch == 1000 && cheat[0] == 0.5D) {
                            continue; // exactly ten ticks between two answers, as a computer with ticks of 100 ms
                        }
                        p.downlinkExtra = batches(batch);
                        double after = run(protocol, p, seed, cheat[0], 70).caughtAfter;
                        assertTrue(after >= 0 && after <= cheat[seed % 2 == 0 ? 1 : 2], protocol + ", answers every "
                                + batch + " ms, speed " + cheat[0] + ", turns " + p.turning + ": confirmed after " + after
                                + " s");
                    }
                }
            }
        }
    }

    /** From 40 s on, everything the server sends arrives once every {@code ms}. */
    private static double[][] batches(double ms) {
        List<double[]> held = new ArrayList<>();
        for (double at = 40_000; at < 70_000; at += 50) {
            held.add(new double[]{at, at + 50, ms - 50 - (at - 40_000) % ms});
        }
        return held.toArray(new double[0][]);
    }
}
