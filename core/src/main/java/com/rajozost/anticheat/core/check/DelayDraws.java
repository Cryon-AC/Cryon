package com.rajozost.anticheat.core.check;

import java.util.Arrays;

/**
 * How long a client waits before it uses an item, and which of several it takes, when only a program can tell the real one
 * from its look-alikes and which is real is drawn anew for each window. A hand cannot see it, so whenever it comes and
 * whichever it takes, that one is real as often as it is drawn, whatever its habits are. A module takes the real one: at its
 * own delays, however uneven, it always is, and what its player does by hand once nothing happens comes later, or not at
 * all.
 *
 * <p>Two things speak against the player, and a report needs {@link Evidence#FIRST} of both:
 *
 * <ul>
 *   <li><b>It knows the draw.</b> Each value is a bet on the draw, placed by what the earlier windows showed at such a delay,
 *       before the draw is looked at: the mean of its exponential is 1 for every hand ({@link Evidence}). Only the way round
 *       a module does it counts.</li>
 *   <li><b>It goes by it.</b> A mod that counts the items of an inventory shows none while all are look-alikes. Its player
 *       may hesitate then, but still uses one as soon as ever more than {@value #TOLD} of the time: they are in the hotbar.
 *       Fewer than one player in a hundred hesitates like that, so this starts at ln 100. While one of them is real the
 *       count is the same wherever it is, and tells nothing.</li>
 * </ul>
 *
 * <p>Not thread-safe; no allocation.
 */
public final class DelayDraws {

    /** The share of look-alikes that whoever draws has to keep to, where all are the same kind. */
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
    /** By bet: what speaks against a hand whose mod counts them. */
    private final double[] goes = new double[SOON.length];
    /** By bet and kind: the windows that fit a module, and the others. */
    private final int[] seen = new int[2 * KINDS * SOON.length];
    /** By bet: how many windows would fit one by chance. */
    private final double[] chance = new double[SOON.length];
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
        return window(!fake, 1D - FAKES, fake, FAKES, true, nanos);
    }

    /**
     * ... in which the draw left one of several real. {@code real}: the one it took, and {@code odds} how often the draw
     * makes that one real; {@code none}: there was none for a module that only looks where a hand can reach, and {@code
     * noneOdds} how often the draw does that; {@code counted}: a mod that counts them shows it.
     */
    public int window(boolean real, double odds, boolean none, double noneOdds, boolean counted, long nanos) {
        windows++;
        if (!knows.add(0, says(real, odds, none, noneOdds, counted, nanos))) {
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
        return Math.min(Math.log(wealth[bet] / SOON.length), FEW + goes[bet]);
    }

    /** Windows that ended with a result. */
    public long windows() {
        return windows;
    }

    double says(boolean fake, long nanos) {
        return says(!fake, 1D - FAKES, fake, FAKES, true, nanos);
    }

    double says(boolean real, double odds, boolean none, double noneOdds, boolean counted, long nanos) {
        double before = 0D;
        double after = 0D;
        for (int i = 0; i < SOON.length; i++) {
            boolean soon = nanos >= 0L && nanos <= SOON[i] * MILLI;
            // A module takes a real one soon; whatever else happens, happens when there is none.
            boolean fits = soon ? real : none;
            double by = soon ? odds : noneOdds;
            int at = 2 * (KINDS * i + (soon ? 0 : nanos >= 0L ? 1 : 2));
            before += wealth[i];
            if (by > 0D && by < 1D) {
                double yes = seen[at] + FITS;
                double module = Math.max(by, yes / (yes + seen[at + 1] + DOES_NOT));
                double says = fits ? module / by : (1D - module) / (1D - by);
                wealth[i] *= says;
                goes[i] += !counted ? Math.log(says) : !none ? 0D : soon ? SOONER : LATER;
                seen[fits ? at : at + 1]++;
                chance[i] += by;
            }
            after += wealth[i];
        }
        return Math.log(after / before);
    }

    /** For a report: how often it did what only the real ones can tell, by the bet that has won most. */
    public String detail(String used) {
        int best = best();
        int fits = 0;
        int all = 0;
        for (int i = 2 * KINDS * best; i < 2 * KINDS * (best + 1); i++) {
            all += seen[i];
            fits += (i & 1) == 0 ? seen[i] : 0;
        }
        return String.format("%s within %d ms only where it held a real one, %d of %d times (%.0f by chance); no player can"
                + " tell them from look-alikes", used, SOON[best], fits, all, chance[best]);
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
        Arrays.fill(goes, 0D);
        Arrays.fill(seen, 0);
        Arrays.fill(chance, 0D);
    }
}
