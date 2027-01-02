package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.Evidence;

/**
 * How many ticks after its crosshair is on a raised shield does the player take out another item? Each number up to
 * {@value #LAST} is a kind of {@link Evidence}. An item taken out in another tick, up to {@value #LONGEST} later or
 * {@value #EARLY} before, speaks against a kind; none at all says nothing.
 *
 * <p>O(1) per tick, no allocation.
 */
final class ShieldReaction {

    static final int LAST = 5;
    static final int KINDS = LAST + 1;
    private static final int EARLY = 5;
    private static final int LONGEST = 20;

    /** Share of the items in the same tick: a module's, and more than any hand's (docs/checks/killaura.md). */
    private static final double MODULE = 0.95D;
    private static final double HAND = 0.7D;
    private static final double SAME = Math.log(MODULE / HAND);
    private static final double OTHER = Math.log((1D - MODULE) / (1D - HAND));

    private final Evidence evidence;
    private final int first;
    private int before = FirstChance.UNKNOWN;
    /** Ticks since the shield could be broken, or -1. */
    private int since = -1;
    /** Items that came as each kind has it, and all it judged, since it began to speak against the hand. */
    private final int[] met = new int[KINDS];
    private final int[] judged = new int[KINDS];

    /** {@code first}: the first of its {@link #KINDS} kinds in {@code evidence}. */
    ShieldReaction(Evidence evidence, int first) {
        this.evidence = evidence;
        this.first = first;
    }

    /**
     * The next tick. {@code can} ({@link FirstChance}): the crosshair is on a raised shield; {@code took}: another item
     * came into the hand; {@code ago}: so many ticks ago one did before this tick. Returns whether it said something.
     */
    boolean tick(int can, boolean took, int ago) {
        boolean opens = can == FirstChance.YES && before == FirstChance.NO;
        before = can;
        if (opens && ago <= EARLY) {
            since = -1;
            return say(-1);
        }
        since = opens ? 0 : since < 0 || can != FirstChance.YES || since == LONGEST ? -1 : since + 1;
        if (since < 0 || !took) {
            return false;
        }
        int at = since;
        since = -1;
        return say(at);
    }

    /** Nothing is known of this tick. */
    void unknown() {
        before = FirstChance.UNKNOWN;
        since = -1;
    }

    private boolean say(int at) {
        for (int kind = 0; kind < KINDS; kind++) {
            judged[kind]++;
            met[kind] += kind == at ? 1 : 0;
            if (!evidence.add(first + kind, kind == at ? SAME : OTHER)) {
                judged[kind] = 0;
                met[kind] = 0;
            }
        }
        return true;
    }

    /** "57 of 58 times another item came out 2 ticks after ...". */
    String text(int kind, String what) {
        return String.format("%d of %d times another item came out %d tick%s after %s", met[kind], judged[kind], kind,
                kind == 1 ? "" : "s", what);
    }
}
