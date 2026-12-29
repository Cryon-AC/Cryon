package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.movement.EyesInWater;

import java.util.function.LongSupplier;

/**
 * The digs of {@link DigDamage} once more, a few ticks later: by then the main thread has told in which of the client's
 * ticks its eyes were in water, where a dig is slower. What each tick did waits here for that. On a modern server only.
 * Network thread.
 */
final class WetDigs {

    /** What waits, more than three seconds of ticks. A power of two. */
    private static final int WAITING = 128;

    private static final byte TICK = 0;
    private static final byte RESTART = 1;
    private static final byte PAUSE = 2;
    private static final byte RESUME = 3;
    private static final byte BREAK = 4;

    private final EyesInWater eyes;
    /** The client's tick now, as {@link #eyes} counts them. */
    private final LongSupplier ticks;
    private final byte[] what = new byte[WAITING];
    /** The client's tick it was in. */
    private final long[] when = new long[WAITING];
    /** As {@link DigDamage}'s sums: what multiplied the item's own speed, and what came of Efficiency. */
    private final double[] share = new double[WAITING];
    private final double[] efficiency = new double[WAITING];
    /** Times which it is with the eyes in water. */
    private final float[] slower = new float[WAITING];
    private final Break[] breaks = new Break[WAITING];
    private long written;
    private long read;
    /** The client's tick now. */
    private long tick;

    private double sumShare;
    private double sumEfficiency;
    private double pausedShare;
    private double pausedEfficiency;

    /** A block that was broken in time for a client with dry eyes. */
    static final class Break {
        int x;
        int y;
        int z;
        int block;
        int item;
        int ticks;
        int delayTicks;
        /** The speed of the item on the block, and what of it breaks the block in one tick. */
        float speed;
        double needed;
        /** The most the dig can have done of the 1 that breaks the block. */
        double damage;
    }

    WetDigs(EyesInWater eyes, LongSupplier ticks) {
        this.eyes = eyes;
        this.ticks = ticks;
    }

    /** The client's next tick begins, or it digs for the first time in one. */
    void inTick() {
        tick = ticks.getAsLong();
    }

    /** One tick of damage. */
    void dug(double share, double efficiency, float slower) {
        int last = (int) (written - 1L & WAITING - 1);
        if (written > read && what[last] == TICK && when[last] == tick && this.slower[last] == slower) {
            this.share[last] += share; // several the client skipped the packets of
            this.efficiency[last] += efficiency;
            return;
        }
        int i = add(TICK);
        this.share[i] = share;
        this.efficiency[i] = efficiency;
        this.slower[i] = slower;
    }

    void restart() {
        add(RESTART);
    }

    void pause() {
        add(PAUSE);
    }

    void resume() {
        add(RESUME);
    }

    void broken(Break broken) {
        breaks[add(BREAK)] = broken;
    }

    private int add(byte kind) {
        if (written - read == WAITING) {
            // The main thread is far behind: what waited longest counts as dry.
            apply((int) (read++ & WAITING - 1), false);
        }
        int i = (int) (written++ & WAITING - 1);
        what[i] = kind;
        when[i] = tick;
        return i;
    }

    /** The next break of which the main thread has told every tick, or null. */
    Break next() {
        while (read < written) {
            int i = (int) (read & WAITING - 1);
            if (!eyes.tells(when[i])) {
                return null;
            }
            read++;
            // The dig in the first tick after a packet goes by the eyes at the start of the tick before; in those the
            // client skipped after it, by where they were from then on.
            Break broken = apply(i, eyes.slow(when[i] - 1L) && eyes.slow(when[i]));
            if (broken != null) {
                return broken;
            }
        }
        return null;
    }

    private Break apply(int i, boolean isWet) {
        switch (what[i]) {
            case TICK:
                double times = isWet ? slower[i] : 1.0D;
                sumShare += share[i] * times;
                sumEfficiency += efficiency[i] * times;
                return null;
            case RESTART:
                sumShare = 0.0D;
                sumEfficiency = 0.0D;
                return null;
            case PAUSE:
                pausedShare = sumShare;
                pausedEfficiency = sumEfficiency;
                return null;
            case RESUME:
                sumShare = pausedShare;
                sumEfficiency = pausedEfficiency;
                return null;
            default:
                Break broken = breaks[i];
                breaks[i] = null;
                broken.damage = (broken.speed * sumShare + (broken.speed > 1.0F ? sumEfficiency : 0.0D))
                        / broken.needed;
                return broken;
        }
    }
}
