package com.rajozost.anticheat.core.check;

import java.util.Arrays;

/**
 * How long a client waits before it uses an item that only a program can tell from a look-alike, drawn anew for each
 * window. A hand cannot see which it has, so at every delay it has the real one as often as not, whatever its habits are.
 * A module works with the real one only: at its own delays, however uneven, it always is real, and what its player does by
 * hand once nothing happens comes later, or not at all.
 *
 * <p>Each value is a bet on the draw, placed by what the earlier windows showed at such a delay, before the draw is looked
 * at: the mean of its exponential is 1 for every hand ({@link Evidence}). Only the way round a module does it counts.
 * Not thread-safe; no allocation.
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

    private final double[] wealth = new double[SOON.length];
    /** By bet and kind: the windows with real items, then those with look-alikes. */
    private final int[] seen = new int[2 * KINDS * SOON.length];

    public DelayDraws() {
        forget();
    }

    /** What a window says, in which the item was used so long after it could be, or {@link #NEVER}, or {@link #IDLE}. */
    public double says(boolean fake, long nanos) {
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
        int best = 0;
        for (int i = 1; i < wealth.length; i++) {
            best = wealth[i] > wealth[best] ? i : best;
        }
        int at = 2 * KINDS * best;
        return used + " within " + SOON[best] + " ms in " + seen[at] + " of " + (seen[at] + seen[at + 2] + seen[at + 4])
                + " chances while it held real ones and " + seen[at + 1] + " of "
                + (seen[at + 1] + seen[at + 3] + seen[at + 5]) + " while it held look-alikes; no player can tell them apart";
    }

    /** Nothing speaks for a module any more: from the start. */
    public void forget() {
        Arrays.fill(wealth, 1D);
        Arrays.fill(seen, 0);
    }
}
