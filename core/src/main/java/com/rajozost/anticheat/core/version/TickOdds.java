package com.rajozost.anticheat.core.version;

import java.util.Arrays;

/**
 * Which ticks a row of flying packets ended, when some ticks had none and the packets came late. Each packet has a last
 * tick it can be from; the odds of an earlier one follow from how late packets come on this line (exponentially, and now
 * and then any time) and from how often this player leaves a tick out.
 *
 * <p>An idle tick before one packet or, instead, before a later one: all packets between them would have come a tick
 * later than they seem, so each of them makes the second less likely. Called for the packets from the newest to the
 * oldest ({@link #newest}, {@link #before}), then asked from the oldest on. No allocation after the constructor.
 */
final class TickOdds {

    /** Ticks a packet can be from: the last possible one and those before it. */
    static final int TICKS = 6;
    private static final double TICK = 50D;
    /** Packets come at least this late on average, ms: frames, and the clock is not exact either. */
    private static final double LEAST = 3D;
    private static final double MOST = 80D;
    /** Any packet may come as late as it likes this often. */
    private static final double SPIKE = 0.0007D;
    /** A tick runs so many ms late on average, and as late as it likes so often. */
    private static final double FRAME = 6D;
    private static final double HANGS = 0.003D;
    /** An idle tick is followed by another so often. */
    private static final double STAYS = 0.4D;

    /** The odds of so many idle ticks in a row, but for how often they start; the last: and more. */
    private static final double[] STAY = new double[64];

    static {
        Arrays.setAll(STAY, i -> i == 0 ? 0D : (1D - STAYS) * Math.pow(STAYS, i - 1));
    }

    /** For each packet held, oldest last: how well those after it fit if it ended its last possible tick less the index. */
    private final double[][] after;
    private final double[] sum = new double[TICKS];
    private final double[] fits = new double[TICKS];
    private int size;

    private double late = 4D * LEAST;
    private double idles = 0.1D;

    TickOdds(int packets) {
        after = new double[packets][TICKS];
    }

    /** A packet came {@code ms} after its tick ran, for all that is known, and {@code gap} idle ticks were before it. */
    void learn(double ms, boolean queued, boolean gap) {
        if (!queued) {
            late += (Math.min(2D * MOST, Math.max(0D, ms)) - late) / 32D;
        }
        idles += ((gap ? 1D : 0D) - idles) / 64D;
    }

    /** A packet hardly ever comes a tick late. */
    boolean steady() {
        return late <= 12D;
    }

    void newest() {
        size = 1;
        Arrays.fill(after[0], 1D);
    }

    /**
     * The packet before the last one told. {@code apart}: the later one's last possible tick less this one's, and
     * {@code ms} how long after that tick was due it came; {@code ran}: the client cannot have sent it sooner after that;
     * {@code queued}: right behind this one.
     */
    void before(int apart, double ms, double ran, boolean queued) {
        double[] next = after[size - 1];
        double[] own = after[size++];
        double most = 0D;
        fit(ms, ran, queued);
        for (int i = 0; i < TICKS; i++) {
            double all = 0D;
            for (int j = 0; j < TICKS; j++) {
                int idle = apart - j + i - 1;
                if (idle >= 0) {
                    all += next[j] * fits[j] * gap(idle);
                }
            }
            own[i] = all;
            most = Math.max(most, all);
        }
        for (int i = 0; i < TICKS && most > 0D; i++) {
            own[i] /= most;
        }
    }

    /**
     * The tick of the oldest packet not yet passed on, as ticks before its last possible one. {@code idle}: idle ticks
     * before it if it ended that one; {@code sure}: the packet before it is certain. Negative ({@code ~ticks}) if it is
     * only the likeliest.
     */
    int oldest(int idle, double ms, double ran, boolean queued, boolean sure, double enough) {
        double[] own = after[size - 1];
        double all = 0D;
        int best = 0;
        fit(ms, ran, queued);
        for (int i = 0; i < TICKS; i++) {
            sum[i] = idle < i && sure ? 0D : own[i] * fits[i] * (sure ? gap(idle - i) : 1D);
            all += sum[i];
            best = sum[i] > sum[best] ? i : best;
        }
        return sum[best] >= enough * all && all > 0D ? best : ~best;
    }

    /** The oldest one was passed on. */
    void pass() {
        size--;
    }

    /**
     * How often a packet comes that late, from each tick. What the client is known to have had before it sent it
     * ({@code ran}) was no delay of the line: then the tick ran late itself, which takes a slow frame.
     */
    private void fit(double ms, double ran, boolean queued) {
        double mean = Math.min(MOST, Math.max(LEAST, late));
        for (int i = 0; i < TICKS; i++) {
            double held = Math.max(0D, ran + i * TICK);
            double way = Math.max(0D, ms + i * TICK - held);
            double fits = queued ? 1D : Math.max(SPIKE, Math.exp(-way / mean));
            this.fits[i] = held == 0D ? fits : fits * Math.max(HANGS, Math.exp(-held / FRAME));
        }
    }

    private double gap(int idle) {
        double starts = Math.min(0.5D, Math.max(0.02D, idles));
        return idle <= 0 ? 1D - starts : starts * STAY[Math.min(idle, STAY.length - 1)];
    }
}
