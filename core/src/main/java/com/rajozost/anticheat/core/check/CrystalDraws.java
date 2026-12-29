package com.rajozost.anticheat.core.check;

/**
 * End crystals that look and work the same for a player whether they are real or not, drawn anew for each window. Two kinds
 * of evidence ({@link Evidence}), each on what comes before anything could tell a hand which it has:
 *
 * <ul>
 *   <li><b>places:</b> the windows a crystal is placed in are as often real as not for a hand, and so are those in which it
 *       places none. A module that looks for the item places in the real ones only.</li>
 *   <li><b>hits:</b> of the windows a crystal is placed in, by whomever, those in which one is hit within a second too. A
 *       module that works while the hand holds crystals leaves the hits out with the look-alikes, though the held button
 *       goes on placing.</li>
 * </ul>
 *
 * <p>Not thread-safe; no allocation but for {@link #detail}.
 */
public final class CrystalDraws {

    /** The share of look-alikes that whoever draws has to keep to. */
    public static final double FAKES = 0.5D;

    private static final int PLACES = 0;
    private static final int HITS = 1;
    /** How often a module places, and hits, with look-alikes and with real ones: its player helps now and then. */
    private static final Draw ACTS = new Draw(FAKES, 0.15D, 0.9D);

    private final Evidence evidence = new Evidence(2);
    private long judged;
    /** Since nothing spoke for a module, for each kind: real ones and look-alikes, and those that were used. */
    private final int[] reals = new int[2];
    private final int[] realsUsed = new int[2];
    private final int[] fakes = new int[2];
    private final int[] fakesUsed = new int[2];

    /** The first crystal of a window, or none; as {@link Evidence#settle()}. */
    public int placed(boolean fake, boolean placed) {
        return add(PLACES, fake, placed);
    }

    /** Whether a hit followed the first crystal. */
    public int followed(boolean fake, boolean hit) {
        return add(HITS, fake, hit);
    }

    private int add(int kind, boolean fake, boolean used) {
        judged++;
        (fake ? fakes : reals)[kind]++;
        if (used) {
            (fake ? fakesUsed : realsUsed)[kind]++;
        }
        if (!evidence.add(kind, ACTS.says(fake, used))) {
            reals[kind] = 0;
            realsUsed[kind] = 0;
            fakes[kind] = 0;
            fakesUsed[kind] = 0;
        }
        return evidence.settle();
    }

    /** Whether more windows can still tell: something speaks for a module, and it is not yet certain. */
    public boolean undecided() {
        return evidence.value() > 0D && evidence.value() < Evidence.FIRST + 2D * Evidence.NEXT;
    }

    /** Reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return evidence.value();
    }

    /** Results so far: up to two of each window. */
    public long judged() {
        return judged;
    }

    public String detail() {
        int kind = evidence.strongest();
        return (kind == PLACES ? "placed end crystals " : "hit the end crystals it placed ") + realsUsed[kind] + " of "
                + reals[kind] + " times while it held real ones and " + fakesUsed[kind] + " of " + fakes[kind]
                + " times while it held look-alikes; no player can tell them apart";
    }
}
