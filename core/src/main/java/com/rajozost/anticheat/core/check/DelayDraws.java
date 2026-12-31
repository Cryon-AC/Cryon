package com.rajozost.anticheat.core.check;

import java.util.Arrays;

/**
 * How long a client waits before it uses an item that only a program can tell from a look-alike, drawn anew for each
 * window. A hand cannot see which it has, so at every delay it has the real one as often as not, whatever its habits are.
 * A module works with the real one only: at its own delays, however uneven, it always is real, and what its player does by
 * hand once nothing happens comes later, or not at all.
 *
 * <p>Two things speak against the player, and a report needs {@link Evidence#FIRST} of both:
 *
 * <ul>
 *   <li><b>It knows the draw.</b> Each value is a bet on the draw, placed by what the earlier windows showed at such a delay,
 *       before the draw is looked at: the mean of its exponential is 1 for every hand ({@link Evidence}). Only the way round
 *       a module does it counts.</li>
 *   <li><b>It goes by it.</b> A mod that counts the items of an inventory shows none while they are look-alikes. Its player
 *       may hesitate then, but still uses one as soon as ever more than {@value #TOLD} of the time: they are in the hotbar.
 *       Fewer than one player in a hundred hesitates like that, so this starts at ln 100.</li>
 * </ul>
 *
 * <p>Not thread-safe; no allocation.
 */
public final class DelayDraws {

    /** The share of look-alikes that whoever draws has to keep to. */
    public static final double FAKES = 0.5D;
    /** It had a reason to use one in the window, and did not. */
    public static final long NEVER = Long.MAX_VALUE;
    /** It had no reason to: some modules do nothing at all without the item, so this tells of them as well. */
    public static final long IDLE = -1L;

    /** What is soon: up to so many ms, one bet each. The best of them soon outweighs the others. */
    private static final long[] SOON = {200L, 400L, 700L, 1_200L};
    private static final long MILLI = 1_000_000L;
    /** What a window can show: used soon, used late or never, no reason to. */
    private static final int KINDS = 3;
    /** A bet starts out as if it had seen this much of a module: windows that fit it, and that do not. */
    private static final double FITS = 1.5D;
    private static final double DOES_NOT = 0.5D;
    /** How often a module and its player use a look-alike as soon as it uses real ones, and how often a hand does at least. */
    private static final double HELPED = 0.05D;
    private static final double TOLD = 0.5D;
    private static final double SOONER = Math.log(HELPED / TOLD);
    private static final double LATER = Math.log((1D - HELPED) / (1D - TOLD));
    private static final double FEW = Math.log(100D);

    private final double[] wealth = new double[SOON.length];
    /** By bet and kind: the windows with real items, then those with look-alikes. */
    private final int[] seen = new int[2 * KINDS * SOON.length];
    private final Evidence knows = new Evidence(1);
    private long windows;

    public DelayDraws() {
        forget();
    }

    /**
     * A window is over, in which the item was used so long after it could be, or {@link #NEVER}, or {@link #IDLE}; as {@link
     * Evidence#settle()}.
     */
    public int window(boolean fake, long nanos) {
        windows++;
        if (!knows.add(0, says(fake, nanos))) {
            forget();
        }
        return knows.settle(evidence());
    }

    /** Whether more windows can still tell: something speaks for a module, and it is not yet certain. */
    public boolean undecided() {
        return knows.value() > 0D && evidence() < Evidence.FIRST + 2D * Evidence.NEXT;
    }

    /** The weaker of the two at the best limit: reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return knows.value() == 0D ? 0D : Math.max(0D, evidence(best()));
    }

    private double evidence(int bet) {
        int at = 2 * KINDS * bet;
        double goes = seen[at + 1] * SOONER + (seen[at + 3] + seen[at + 5]) * LATER;
        return Math.min(Math.log(wealth[bet] / SOON.length), FEW + goes);
    }

    /** Windows that ended with a result. */
    public long windows() {
        return windows;
    }

    double says(boolean fake, long nanos) {
        double before = 0D;
        double after = 0D;
        for (int i = 0; i < SOON.length; i++) {
            boolean soon = nanos >= 0L && nanos <= SOON[i] * MILLI;
            int at = 2 * (KINDS * i + (soon ? 0 : nanos >= 0L ? 1 : 2));
            // A module uses real ones soon; whatever else happens, happens with look-alikes.
            double fits = seen[soon ? at : at + 1] + FITS;
            double not = seen[soon ? at + 1 : at] + DOES_NOT;
            double module = Math.max(0.5D, fits / (fits + not));
            before += wealth[i];
            wealth[i] *= 2D * (soon != fake ? module : 1D - module);
            after += wealth[i];
            seen[fake ? at + 1 : at]++;
        }
        return Math.log(after / before);
    }

    /** For a report: how often it used them soon, by the bet that has won most. */
    public String detail(String used) {
        int best = best();
        int at = 2 * KINDS * best;
        return used + " within " + SOON[best] + " ms in " + seen[at] + " of " + (seen[at] + seen[at + 2] + seen[at + 4])
                + " chances while it held real ones and " + seen[at + 1] + " of "
                + (seen[at + 1] + seen[at + 3] + seen[at + 5]) + " while it held look-alikes; no player can tell them apart";
    }

    private int best() {
        int best = 0;
        for (int i = 1; i < wealth.length; i++) {
            best = evidence(i) > evidence(best) ? i : best;
        }
        return best;
    }

    /** Nothing speaks for a module any more: from the start. */
    void forget() {
        Arrays.fill(wealth, 1D);
        Arrays.fill(seen, 0);
    }
}
