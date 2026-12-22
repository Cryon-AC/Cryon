package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Timer for 1.9+ clients that skip idle ticks (1.9-1.21.1 through ViaVersion): a tick that neither moved past the move
 * threshold, turned nor changed onGround sends nothing; every 20 ticks a position goes out anyway
 * ({@code LocalPlayer.sendPosition}). The simulated client stands, walks, sprint-jumps and falls from towers at 60 fps
 * through a jittery network; transactions every 50 ms, answered at the start of a frame. Optionally ViaVersion's idle
 * task (on a proxy, or with {@code nms-player-ticking: false}) fills every 50 ms without a packet with a status-only
 * one on its own clock ({@code MovementTracker}). A legit client fails nothing in any of them; a fast timer is caught
 * by TimerA/C, a slow timer while falling by TimerB.
 */
class TimerSkippedTicksTest {

    private static final double MS = 1_000_000.0D;
    /** 1.12.2: the move threshold 0.03 of 1.9-1.18.1. */
    private static final int PROTOCOL = 340;
    private static final double GROUND = 64.0D;

    private static final int IDLE = 0;
    private static final int WALK = 1;
    private static final int JUMP = 2;
    private static final int FALL = 3;
    /** Flying in place, drifting 0.012 a tick: no fall, a packet every third tick. */
    private static final int HOVER = 4;
    /** A 1.13+ player idle in water: sinks 0.025 a tick, under the move threshold. */
    private static final int SINK = 5;

    /** Failed ticks of TimerA, B, C. */
    private static long[] run(long seed, double seconds, double pingMs, double jitterMs, double speed, boolean filler,
                              int[] modes) {
        Random rnd = new Random(seed);
        List<double[]> events = new ArrayList<>(); // {arrival ms, order, kind, id | hasPos, x, y, z, ground}
        double[] order = {0};
        double end = seconds * 1000.0D;
        // Server: a transaction every 50 ms; its arrival at the client.
        List<double[]> down = new ArrayList<>();
        double lastDown = 0;
        short tx = -1;
        for (double s = 0; s < end; s += 50) {
            events.add(new double[]{s, order[0]++, 0, tx});
            double arrive = Math.max(lastDown, s + pingMs / 2 + rnd.nextDouble() * jitterMs);
            lastDown = arrive;
            down.add(new double[]{arrive, tx});
            tx--;
        }
        // Client: 60 fps frames; answers first, then the ticks the timer owes (at most 10).
        double lastUp = 0;
        double partial = 0;
        double last = 1000;
        int next = 0;
        double x = 0;
        double y = GROUND;
        double vy = 0;
        boolean ground = true;
        double sentX = x;
        double sentY = y;
        boolean sentGround = true;
        int sinceSent = 0;
        int mode = IDLE;
        int modeTicks = 20;
        for (double t = 1000; t < end; t += 1000.0D / 60.0D * (0.8D + rnd.nextDouble() * 0.4D)) {
            double delay = pingMs / 2 + rnd.nextDouble() * jitterMs;
            double arrive = Math.max(lastUp, t + delay);
            while (next < down.size() && down.get(next)[0] <= t) {
                events.add(new double[]{arrive, order[0]++, 1, down.get(next)[1]});
                next++;
            }
            partial += (t - last) / 50.0D * (t > 5000 ? speed : 1.0D);
            last = t;
            int n = Math.min(10, (int) partial);
            partial -= n;
            for (int i = 0; i < n; i++) {
                if (--modeTicks <= 0 && ground) {
                    mode = modes[rnd.nextInt(modes.length)];
                    modeTicks = 20 + rnd.nextInt(60);
                    if (mode == FALL) {
                        // Off the top of a tower: the next ticks fall 30 blocks.
                        y = GROUND + 30.0D;
                        vy = 0;
                        ground = false;
                    } else if (mode == HOVER || mode == SINK) {
                        y = GROUND + 5.0D;
                        vy = 0;
                        ground = false;
                    }
                }
                if (mode == HOVER || mode == SINK) {
                    if (modeTicks <= 0) {
                        // Lands (or reaches the floor) when the mode ends.
                        y = GROUND;
                        ground = true;
                    } else {
                        x += 0.012D;
                        y -= mode == SINK ? 0.025D : 0.0D;
                    }
                } else if (mode == WALK) {
                    x += 0.2158D;
                } else if (mode == JUMP) {
                    if (ground) {
                        vy = 0.42D;
                    }
                    x += 0.32D;
                }
                if (mode != HOVER && mode != SINK && (!ground || mode == JUMP)) {
                    y += vy;
                    vy = (vy - 0.08D) * 0.98D;
                    ground = y <= GROUND;
                    if (ground) {
                        y = GROUND;
                        vy = 0;
                    }
                }
                double dx = x - sentX;
                double dy = y - sentY;
                boolean moved = dx * dx + dy * dy > 9.0E-4D || ++sinceSent >= 20;
                if (moved) {
                    sentX = x;
                    sentY = y;
                    sinceSent = 0;
                    sentGround = ground;
                    events.add(new double[]{arrive, order[0]++, 2, 1, x, y, 0, ground ? 1 : 0});
                } else if (ground != sentGround) {
                    sentGround = ground;
                    events.add(new double[]{arrive, order[0]++, 2, 0, 0, 0, 0, ground ? 1 : 0});
                }
            }
        }
        events.sort((a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0]) : Double.compare(a[1], b[1]));
        if (filler) {
            events = fill(events, end);
        }
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "skip");
        ctx.clientVersion(0, PROTOCOL);
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(timer);
        ctx.addTeleportAnswerListener(timer);
        for (double[] e : events) {
            long nanos = Math.round(e[0] * MS);
            if (e[2] == 0) {
                ctx.serverTransaction(nanos, 0, (short) e[3], false);
            } else if (e[2] == 1) {
                ctx.clientTransaction(nanos, 0, (short) e[3], true);
            } else {
                ctx.clientFlying(nanos, e[3] == 1, e[4], e[5], e[6], false, 0F, 0F, e[7] == 1);
            }
        }
        return new long[]{timer.failedTicks(CheckType.TIMER_A), timer.failedTicks(CheckType.TIMER_B),
                timer.failedTicks(CheckType.TIMER_C)};
    }

    /**
     * ViaVersion's idle task every 50 ms of its own clock: a status-only packet with the last ground when the next
     * idle time has come; every movement packet (and every idle one) moves that time 50 ms on, at most 1 s behind.
     */
    private static List<double[]> fill(List<double[]> in, double end) {
        List<double[]> out = new ArrayList<>();
        double nextIdle = 0;
        double ground = 1;
        int i = 0;
        for (double c = 0; c < end; c += 50) {
            while (i < in.size() && in.get(i)[0] <= c) {
                double[] e = in.get(i++);
                if (e[2] == 2) {
                    nextIdle = Math.max(nextIdle + 50, e[0] - 1000);
                    ground = e[7];
                }
                out.add(e);
            }
            if (c >= nextIdle) {
                nextIdle = Math.max(nextIdle + 50, c - 1000);
                out.add(new double[]{c, -1, 2, 0, 0, 0, 0, ground});
            }
        }
        while (i < in.size()) {
            out.add(in.get(i++));
        }
        return out;
    }

    private static final int[] EVERYTHING = {IDLE, WALK, JUMP, FALL};

    @Test
    void legitSkippingClientsFailNothing() {
        double[][] nets = {{20, 0}, {80, 40}, {150, 80}, {300, 200}};
        for (boolean filler : new boolean[]{false, true}) {
            for (double[] net : nets) {
                for (long seed = 1; seed <= 3; seed++) {
                    long[] f = run(seed, 300, net[0], net[1], 1.0D, filler, EVERYTHING);
                    assertEquals(0L, f[0] + f[1] + f[2], String.format("%.0f +- %.0f ms, filler %b, seed %d: A %d B %d"
                            + " C %d", net[0], net[1], filler, seed, f[0], f[1], f[2]));
                }
            }
        }
    }

    @Test
    void hoveringOrSinkingInWaterFailsNothing() {
        // Neither falls freely: a fall proof from the move into the last packet (0 or -0.025 a tick) would be wrong,
        // and the ticks they skip would count as missing (fuzzer seeds 3000008 and 3000187, both hovering in flight).
        for (int mode : new int[]{HOVER, SINK}) {
            for (long seed = 1; seed <= 3; seed++) {
                long[] f = run(seed, 300, 80, 40, 1.0D, false, new int[]{IDLE, mode});
                assertEquals(0L, f[0] + f[1] + f[2], String.format("mode %d, seed %d: A %d B %d C %d", mode, seed,
                        f[0], f[1], f[2]));
            }
        }
    }

    @Test
    void fastTimerIsCaughtWhileMoving() {
        for (boolean filler : new boolean[]{false, true}) {
            long[] f = run(7, 120, 80, 40, 1.05D, filler, new int[]{WALK, JUMP});
            System.out.printf("1.9+ client, timer 1.05, filler %b: A %d B %d C %d%n", filler, f[0], f[1], f[2]);
            assertTrue(f[0] + f[2] >= 20, "a 5% timer while moving fails TimerA/C: " + f[0] + " + " + f[2]);
        }
    }

    @Test
    void slowTimerIsCaughtWhileFalling() {
        long[] f = run(11, 300, 80, 40, 0.6D, false, new int[]{FALL});
        System.out.printf("1.9+ client, timer 0.6 falling from towers: A %d B %d C %d%n", f[0], f[1], f[2]);
        assertTrue(f[1] > 0, "TimerB judges the falls");
    }
}
