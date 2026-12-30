package com.rajozost.anticheat.core.check.criticals;

import java.util.Arrays;

/** CriticalsC: how late the ticks of a fall came, and whether the client's frames explain it. */
final class FallFrames {

    /** Tick intervals (the fall's included) the client's frame time is read from. */
    static final int FRAME_TICKS = 24;
    /**
     * Widest spread (share of a frame) of the two heaps of tick intervals a frame grid makes. The halves of one heap
     * spread at least 0.29 of the distance between them (even jitter), usually 0.35 or more.
     */
    static final double GRID_SPREAD = 0.25D;
    /** How far (share of a frame) the lower heap may lie from a multiple of the frame. */
    static final double GRID_OFFSET = 0.2D;
    /** Longest frame (ms): the frame limit's lowest setting is 10 fps. Longer silences are held packets. */
    static final double MAX_FRAME_MS = 110.0D;
    /**
     * Longest frame (ms) of a computer too slow for that: 5 fps. Its ticks come together in every frame, and the frames
     * are even: within {@link #SLOW_SPREAD} of one. Packets a lag cheat holds come at least twice as unevenly.
     */
    static final double SLOWEST_FRAME_MS = 210.0D;
    static final double SLOW_SPREAD = 0.1D;
    /** How many deviations of the intervals a tick on time may come later than a frame. */
    static final double GRID_SIGMAS = 3.0D;
    /**
     * Least deviation (ms) of tick intervals whose heaps the line's jitter blurred that may be frames. High frame rates
     * stay below it up to about 25 ms of jitter.
     */
    static final double BLURRED_SPREAD_MS = 11.0D;
    /** Skewness of the intervals from which a few of them were two frames, or none, instead of one. */
    static final double FRAME_SKEW = 0.8D;

    /** The last tick intervals (ms). */
    private final double[] steps = new double[FRAME_TICKS];
    private int stepNext;
    /** What a tick of this fall takes on time (ms). */
    private double tickMs = FallTimer.TICK_MS;
    /** How late the fall's last tick came against the least late one before it, and the most it was (ms). */
    private double late;
    private double rise;

    FallFrames() {
        Arrays.fill(steps, FallTimer.TICK_MS);
    }

    /** Every tick, {@code step} ms after the one before it. */
    void tick(double step) {
        steps[stepNext] = step;
        stepNext = (stepNext + 1) % FRAME_TICKS;
    }

    void fallStarts(double tickMs) {
        this.tickMs = tickMs;
        late = 0.0D;
        rise = 0.0D;
    }

    /** A tick of the fall that came {@code step} ms after the one before it. */
    void late(double step) {
        late = Math.max(0.0D, late + step - tickMs);
        rise = Math.max(rise, late);
    }

    /**
     * Whether the frames of a client on time explain that a fall came {@link #rise} ms late. A tick runs in the first
     * frame after it is due, so it is late by less than a frame, and the tick intervals of a client whose frames do not
     * divide 50 ms are {@code k} and {@code k + 1} frames: two heaps a frame apart, the lower one at a multiple of it.
     * A slow timer comes later with every tick, whatever the frames: further than one.
     *
     * <p>Jitter near the frame time blurs the heaps, but not what is left of them. Two heaps {@code f} apart deviate by
     * at most {@code f / 2}, so the frame is at least twice the deviation. And jitter is even to both sides: a long tail
     * is the odd tick of two frames where most took one, so the frame is just under 50 ms; a short one the odd frame with
     * two ticks, so it is over 50 ms, {@code 50 + deviation^2 / 50}.
     */
    boolean explainFall() {
        double least = Double.POSITIVE_INFINITY;
        double most = Double.NEGATIVE_INFINITY;
        for (double step : steps) {
            least = Math.min(least, step);
            most = Math.max(most, step);
        }
        double middle = (least + most) / 2.0D;
        double longSum = 0.0D;
        double shortSum = 0.0D;
        double squares = 0.0D;
        int longs = 0;
        for (double step : steps) {
            squares += step * step;
            if (step > middle) {
                longSum += step;
                longs++;
            } else {
                shortSum += step;
            }
        }
        int shorts = FRAME_TICKS - longs;
        if (longs == 0) {
            return false;
        }
        double low = shortSum / shorts;
        double frame = longSum / longs - low;
        double jitter = Math.sqrt(Math.max(0.0D, squares - shortSum * low - longSum * (low + frame)) / FRAME_TICKS);
        double multiple = low / frame;
        double spreadLimit = frame <= MAX_FRAME_MS ? GRID_SPREAD : frame <= SLOWEST_FRAME_MS ? SLOW_SPREAD : 0.0D;
        if (jitter <= frame * spreadLimit && Math.abs(multiple - Math.rint(multiple)) <= GRID_OFFSET) {
            return rise <= frame + GRID_SIGMAS * jitter;
        }
        double mean = (longSum + shortSum) / FRAME_TICKS;
        double cubes = 0.0D;
        for (double step : steps) {
            cubes += (step - mean) * (step - mean) * (step - mean);
        }
        double spread = Math.sqrt(Math.max(0.0D, squares / FRAME_TICKS - mean * mean));
        if (spread < BLURRED_SPREAD_MS || 2.0D * spread > MAX_FRAME_MS) {
            return false;
        }
        double skew = cubes / FRAME_TICKS / (spread * spread * spread);
        return rise <= (skew >= FRAME_SKEW ? tickMs
                : skew <= -FRAME_SKEW ? tickMs + spread * spread / tickMs : 2.0D * spread);
    }
}
