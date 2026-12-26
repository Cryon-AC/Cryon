package com.rajozost.anticheat.core.check.criticals;

/**
 * CriticalsD's measure: how much more often a tick was held on the way down than at any other time. A line that loses or
 * delays packets holds ticks whatever the player does, but it changes with time, and a tick with an attack shows a hold
 * the others do not. So all ticks compared are of the same time, and those with an attack and those without are each
 * compared with their own kind (the Cochran-Mantel-Haenszel statistic).
 */
final class HeldTicks {

    /** Judged ticks kept: half a minute. */
    static final int KEPT = 600;
    private static final int FELL = 4;
    private static final int HELD = 2;
    /** With an attack: 1, without: 0. */
    private static final int KINDS = 2;

    private final byte[] ring = new byte[KEPT];
    /** How many of the kept ticks are of each sort. */
    private final int[] ticks = new int[FELL + HELD + KINDS];
    private int size;
    private int next;

    void add(boolean fell, boolean attacked, boolean held) {
        int tick = (fell ? FELL : 0) | (held ? HELD : 0) | (attacked ? 1 : 0);
        if (size == KEPT) {
            ticks[ring[next]]--;
        } else {
            size++;
        }
        ring[next] = (byte) tick;
        ticks[tick]++;
        next = (next + 1) % KEPT;
    }

    /** Held ticks on the way down. */
    int heldFalling() {
        return held(FELL);
    }

    /**
     * How many deviations more of the ticks on the way down were held than chance gives them of all held ticks; 0
     * without other ticks to compare with.
     */
    double sigmas() {
        double excess = 0.0D;
        double variance = 0.0D;
        for (int kind = 0; kind < KINDS; kind++) {
            double falling = ticks[FELL | kind] + ticks[FELL | HELD | kind];
            double others = ticks[kind] + ticks[HELD | kind];
            double held = ticks[HELD | kind] + ticks[FELL | HELD | kind];
            double all = falling + others;
            if (falling > 0.0D && others > 0.0D) {
                excess += ticks[FELL | HELD | kind] - falling * held / all;
                variance += falling * others * held * (all - held) / (all * all * (all - 1.0D));
            }
        }
        return variance > 0.0D ? excess / Math.sqrt(variance) : 0.0D;
    }

    /** For the alert. */
    String shares() {
        return "held in " + share(FELL) + " ticks on the way down, " + share(0) + " others";
    }

    private int held(int when) {
        return ticks[when | HELD] + ticks[when | HELD | 1];
    }

    private String share(int when) {
        int all = held(when) + ticks[when] + ticks[when | 1];
        return String.format("%.0f%% of %d", all == 0 ? 0.0D : 100.0D * held(when) / all, all);
    }
}
