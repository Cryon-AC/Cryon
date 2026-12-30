package com.rajozost.anticheat.core.check;


/**
 * What speaks against a hand, from several kinds of it. Each kind is a CUSUM of values whose exponential has a mean of at
 * most 1 for a hand (a likelihood ratio, or an e-value): on average a hand needs {@code exp(x)} values and more to reach
 * {@code x} (Lorden). The report goes by the strongest kind and comes {@code ln(kinds)} later, so all of them together
 * report a hand no more often than one alone would. One check, however many ways a module gives itself away.
 *
 * <p>Not thread-safe; no allocation.
 */
public final class Evidence {

    /** Evidence of the first report. */
    public static final double FIRST = Math.log(1.0E6D);
    /** Evidence between two reports after it. */
    public static final double NEXT = Math.log(10.0D);

    private final double[] kinds;
    private final double choice;
    private double reported;

    public Evidence(int kinds) {
        this(kinds, Math.log(kinds));
    }

    private Evidence(int kinds, double choice) {
        this.kinds = new double[kinds];
        this.choice = choice;
    }

    /**
     * For events that each speak to one kind only (hits, by hotbar slot): every kind sees its own share of them, so all
     * of them together report a hand no more often than one that sees all, and none has to come later.
     */
    public static Evidence split(int kinds) {
        return new Evidence(kinds, 0D);
    }

    /** Adds {@code value} to {@code kind}; false when nothing is left that speaks for it. */
    public boolean add(int kind, double value) {
        kinds[kind] = Math.max(0D, kinds[kind] + value);
        return kinds[kind] > 0D;
    }

    /** After the {@link #add}s of an event: 1 for a report, -1 when what was reported does not hold any more, else 0. */
    public int settle() {
        return settle(value());
    }

    /** ... when the event speaks no louder than {@code now}. */
    int settle(double now) {
        if (now >= (reported == 0D ? FIRST : reported + NEXT)) {
            reported = now;
            return 1;
        }
        if (reported > 0D && now < FIRST / 2D) {
            reported = 0D;
            return -1;
        }
        return 0;
    }

    /** The kind that speaks loudest. */
    public int strongest() {
        int best = 0;
        for (int i = 1; i < kinds.length; i++) {
            best = kinds[i] > kinds[best] ? i : best;
        }
        return best;
    }

    /** Evidence of the strongest kind, reported from {@link #FIRST} on. */
    public double value() {
        return Math.max(0D, kinds[strongest()] - choice);
    }
}
