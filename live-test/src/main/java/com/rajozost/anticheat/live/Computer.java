package com.rajozost.anticheat.live;

import java.util.Random;
import java.util.concurrent.locks.LockSupport;

/**
 * What a bot's computer costs it besides its frame rate: ticks that take time, and freezes at any place in a frame,
 * also between the packets it answers and inside a tick. Some freezes (garbage collection) stop the whole game, the
 * network thread that answers keep-alives too; in the others only the game thread stands still.
 */
public final class Computer {

    /** The places in a frame where time passes: between two packets, in a tick, after the ticks. */
    private static final int PLACES_IN_TICK = 3;

    /** How long a tick takes, give or take 30 %. */
    private final double tickMs;
    private final double freezesPerMinute;
    private final int freezeMinMs;
    private final int freezeMaxMs;
    /** The share of the freezes that stop the network thread too. */
    private static final double WHOLE = 0.4D;

    private Random random;
    private volatile long networkUntil;
    private int freezeAt = -1;
    private final double[] parts = new double[PLACES_IN_TICK];
    public int freezes;

    public Computer(double tickMs, double freezesPerMinute, int freezeMinMs, int freezeMaxMs) {
        this.tickMs = tickMs;
        this.freezesPerMinute = freezesPerMinute;
        this.freezeMinMs = freezeMinMs;
        this.freezeMaxMs = freezeMaxMs;
    }

    void seed(long seed) {
        random = new Random(seed);
    }

    /** At the start of a tick: how its time is spread, and whether it freezes in it. */
    void startTick() {
        double sum = 0.0D;
        for (int i = 0; i < PLACES_IN_TICK; i++) {
            parts[i] = random.nextDouble();
            sum += parts[i];
        }
        double whole = tickMs * (0.7D + 0.6D * random.nextDouble());
        for (int i = 0; i < PLACES_IN_TICK; i++) {
            parts[i] *= whole / sum;
        }
        // A third of the freezes hit between packets or frames (betweenPackets).
        freezeAt = random.nextDouble() < freezesPerMinute * 2.0D / 3.0D / 1200.0D ? random.nextInt(PLACES_IN_TICK) : -1;
    }

    /** At a place in the tick: 0 before the clicks, 1 between them and the move, 2 after the movement packet. */
    void inTick(int place) {
        park((long) (parts[place] * 1.0E6D));
        if (freezeAt == place) {
            freeze();
        }
    }

    /** Once a frame, before one of its packets or its ticks. */
    void betweenPackets(int fps) {
        if (random.nextDouble() < freezesPerMinute / 3.0D / 60.0D / fps) {
            freeze();
        }
    }

    private void freeze() {
        freezes++;
        long nanos = (freezeMinMs + (long) (random.nextDouble() * (freezeMaxMs - freezeMinMs))) * 1_000_000L;
        if (random.nextDouble() < WHOLE) {
            networkUntil = System.nanoTime() + nanos;
        }
        park(nanos);
    }

    /** Network thread, before each packet: a game that stands still as a whole reads nothing. */
    void network() {
        long wait = networkUntil - System.nanoTime();
        if (networkUntil != 0L && wait > 0L) {
            park(wait);
        }
    }

    private static void park(long nanos) {
        long until = System.nanoTime() + nanos;
        long left = nanos;
        while (left > 0L) {
            LockSupport.parkNanos(left);
            left = until - System.nanoTime();
        }
    }
}
