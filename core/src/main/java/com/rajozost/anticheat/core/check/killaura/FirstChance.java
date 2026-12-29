package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.Evidence;

/**
 * How many ticks after the first one in which it can does the player hit? In that tick everything a hit needs is there,
 * and in the tick before it something was missing: the hand has to foresee it, or to react to it.
 *
 * <p>Each number of ticks up to {@value #LAST} is a kind of {@link Evidence} of its own, and so is each two in a row, for
 * a module that waits for a random part of a tick or more. A hit in another tick, none though it still could, or a miss
 * just before speaks against a kind. When the chance is gone before a kind's tick, the kind learns nothing.
 *
 * <p>O(1) per tick, no allocation.
 */
final class FirstChance {

    /** {@link #tick}: nobody can be hit, it is not known, somebody can. */
    static final int NO = 0;
    static final int UNKNOWN = 1;
    static final int YES = 2;

    private static final int LAST = 5;
    /** The kinds of one tick, then those of two. */
    static final int KINDS = 2 * LAST + 1;

    /** Share of the hits in the same tick: a module's, and more than any hand's (docs/checks/killaura.md). */
    private static final double MODULE = 0.95D;
    private static final double HAND = 0.7D;
    /** In the same two ticks. */
    private static final double MODULE_PAIR = 0.985D;
    private static final double HAND_PAIR = 0.92D;
    private static final double SAME = Math.log(MODULE / HAND);
    private static final double OTHER = Math.log((1D - MODULE) / (1D - HAND));
    private static final double SAME_PAIR = Math.log(MODULE_PAIR / HAND_PAIR);
    private static final double OTHER_PAIR = Math.log((1D - MODULE_PAIR) / (1D - HAND_PAIR));

    private final Evidence evidence;
    private final int first;
    private int before = UNKNOWN;
    /** Ticks since the first chance, or -1. */
    private int since = -1;

    /** Hits that came as each kind has it, and all it judged, since it began to speak against the hand. */
    private final int[] met = new int[KINDS];
    private final int[] judged = new int[KINDS];

    /** {@code first}: the first of its {@link #KINDS} kinds in {@code evidence}. */
    FirstChance(Evidence evidence, int first) {
        this.evidence = evidence;
        this.first = first;
    }

    /**
     * The next tick. {@code missed}: the player clicked on nothing just before a chance that would have been one;
     * {@code brief}: the chance is over in two or three ticks, whatever the player does, so a hand hits within two of
     * them too. Returns whether it said something.
     */
    boolean tick(int can, boolean hit, boolean missed, boolean brief) {
        boolean opens = can == YES && before == NO;
        before = can;
        if (opens && missed) {
            for (int kind = 0; kind < KINDS; kind++) {
                say(kind, false);
            }
            return true;
        }
        since = opens ? 0 : since < 0 || can != YES ? -1 : since + 1;
        if (since < 0) {
            return false;
        }
        for (int kind = 0; kind < KINDS; kind++) {
            int to = to(kind);
            if ((hit ? to >= since : to == since) && !(brief && kind > LAST)) {
                say(kind, hit && from(kind) <= since);
            }
        }
        since = hit || since == LAST ? -1 : since;
        return true;
    }

    /** A chance came, and the player neither hit nor lost it yet. */
    boolean open() {
        return since >= 0;
    }

    /** Nothing is known of this tick. */
    void unknown() {
        before = UNKNOWN;
        since = -1;
    }

    private static int from(int kind) {
        return kind <= LAST ? kind : kind - LAST - 1;
    }

    private static int to(int kind) {
        return kind <= LAST ? kind : kind - LAST;
    }

    private void say(int kind, boolean same) {
        double value = kind <= LAST ? same ? SAME : OTHER : same ? SAME_PAIR : OTHER_PAIR;
        judged[kind]++;
        met[kind] += same ? 1 : 0;
        if (!evidence.add(first + kind, value)) {
            judged[kind] = 0;
            met[kind] = 0;
        }
    }

    /** "57 of 58 hits came 0-1 ticks after ...". */
    String text(int kind, String what) {
        int to = to(kind);
        return String.format("%d of %d hits came %s%d tick%s after %s", met[kind], judged[kind],
                to == from(kind) ? "" : from(kind) + "-", to, to == 1 ? "" : "s", what);
    }
}
