package com.rajozost.anticheat.core.check.xray;

import com.rajozost.anticheat.core.check.Evidence;

/**
 * A player digs to one of {@code open} hidden places that look alike, and only one of them, drawn at random, holds an ore.
 * Whoever cannot see it finds the ore once in {@code open} times, whatever its reasons to dig there are; whoever sees it
 * does so {@value #SEEKS} of the time (on its way it may pass another). The logarithm of how much likelier the second is
 * makes the {@link Evidence}: for a hand the mean of its exponential is 1. Not thread-safe; no allocation.
 */
final class OreDraw {

    /** How often a player who sees the ore finds it before any other place. */
    static final double SEEKS = 0.6D;

    private final Evidence evidence = new Evidence(1);
    /** Since nothing spoke against a hand. */
    private int ores;
    private int empty;
    private long judged;

    /** One place is reached while {@code open} were left, this one among them; as {@link Evidence#settle()}. */
    int reached(boolean ore, int open) {
        judged++;
        ores += ore ? 1 : 0;
        empty += ore ? 0 : 1;
        if (!evidence.add(0, says(ore, open))) {
            ores = 0;
            empty = 0;
        }
        return evidence.settle();
    }

    static double says(boolean ore, int open) {
        if (open <= 1) {
            return 0D; // nothing was left to choose
        }
        double chance = 1D / open;
        double seeks = Math.max(SEEKS, chance);
        return ore ? Math.log(seeks / chance) : Math.log((1D - seeks) / (1D - chance));
    }

    double evidence() {
        return evidence.value();
    }

    long judged() {
        return judged;
    }

    /** {@code 6 of the 7 hidden places it dug to}. */
    String counts() {
        return ores + " of the " + (ores + empty) + " hidden places it dug to";
    }
}
