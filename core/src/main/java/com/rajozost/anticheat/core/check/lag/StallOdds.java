package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.util.Chance;

/** The last stalls: whether each held the moment a cheat waits for, and the chance that it did by itself. */
final class StallOdds {

    private final boolean[] held;
    private final double[] chance;
    private int next;
    private int size;
    /** Of the stalls measured last ({@link #log10}): those that held it, and how many chance would have. */
    int hits;
    double expected;

    StallOdds(int capacity) {
        held = new boolean[capacity];
        chance = new double[capacity];
    }

    void add(boolean heldIt, double byItself) {
        held[next] = heldIt;
        chance[next] = byItself;
        next = (next + 1) % held.length;
        size = Math.min(held.length, size + 1);
    }

    int size() {
        return size;
    }

    void clear() {
        next = 0;
        size = 0;
    }

    /**
     * The chance (log10) that so many of the newest {@code n} held it: a binomial tail at their average chance, an upper
     * bound when the chances differ. O(n).
     */
    double log10(int n) {
        hits = 0;
        expected = 0.0D;
        for (int k = 1; k <= n; k++) {
            int i = (next - k + held.length) % held.length;
            hits += held[i] ? 1 : 0;
            expected += chance[i];
        }
        return Chance.log10Binomial(n, hits, expected / n);
    }
}
