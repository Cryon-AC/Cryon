package com.rajozost.anticheat.core.check.lag;

/**
 * BacktrackB's measurement: how much the server's packets were held back in the last {@value #WINDOW_SECONDS} s of a
 * fight, and how likely this player's own line is to do that by itself. It counts the holds of {@value #MIN_HOLD_MS}
 * ms or more (excess above the floor, smooth ticks, as BacktrackA). Slinky Blink In, Backtrack and Knockback Delay hold
 * for their delay again and again, but only when a target is near; a bad line holds as much while the player walks
 * alone (a bad wifi: 1.9 s in 10 s).
 *
 * <p>What the line does by itself comes from the time out of combat: how much it held, and how unevenly. Its holds are
 * taken to come at random. For a sum of random holds {@code u = sum(x^2) / sum(x)} is the hold that gives the sum's
 * mean and variance, so held time divided by {@code u} counts like equal holds; the fight's own holds count in it too,
 * for a line's longest ones are rare. How often they come is only known from a few of them, so the count in a fight is
 * negative binomial (Poisson with a gamma rate): a short calm proves less than a long one.
 *
 * <p>Network thread. O({@value #CAPACITY}) per hold, no allocation.
 */
final class HoldChance {

    static final int WINDOW_SECONDS = 10;
    static final int MIN_HOLD_MS = 150;
    /** Less held time than this, or fewer holds, gains a cheat little and is not judged. */
    static final int MIN_HELD_MS = 750;
    static final int MIN_HOLDS = 3;
    /** Seconds out of combat needed to know the line. */
    static final int MIN_CALM_SECONDS = 20;
    /** The most likely the line may be to hold this much by itself. One fight asks many times: once for every hold. */
    static final double CHANCE = 0.001D;
    /** What every line is taken to have done before it is known: one hold of this length in this time. */
    static final double PRIOR_HOLD_SECONDS = 0.2D;
    static final int PRIOR_SECONDS = 10;
    private static final int CAPACITY = 64;
    private static final long WINDOW_NANOS = WINDOW_SECONDS * 1_000_000_000L;

    // Start and excess of the last holds in combat, newest at next - 1.
    private final long[] starts = new long[CAPACITY];
    private final long[] excesses = new long[CAPACITY];
    private int next;
    private int count;
    /** Out of combat, decayed: the time, the held time in it, and the sum of the holds' squares. */
    private double calmSeconds;
    private double calmHeld;
    private double calmSquares;
    /** The window that ended with the last hold. */
    private double held;
    private double squares;
    private int holds;

    void decay(double keep) {
        calmSeconds *= keep;
        calmHeld *= keep;
        calmSquares *= keep;
    }

    void calmTime(double seconds) {
        calmSeconds += seconds;
    }

    void calmHold(long excess) {
        double seconds = excess / 1e9;
        calmHeld += seconds;
        calmSquares += seconds * seconds;
    }

    /** A hold in combat; true if this line hardly ever holds as much by itself as in the window that ends with it. */
    boolean fightHold(long start, long excess, double marginMs) {
        starts[next] = start;
        excesses[next] = excess;
        next = (next + 1) % CAPACITY;
        count = Math.min(CAPACITY, count + 1);
        held = 0.0D;
        squares = 0.0D;
        holds = 0;
        for (int k = 0; k < count; k++) {
            if (start - starts[k] <= WINDOW_NANOS) {
                double seconds = excesses[k] / 1e9;
                held += seconds;
                squares += seconds * seconds;
                holds++;
            }
        }
        return holds >= MIN_HOLDS && held * 1000.0D >= MIN_HELD_MS + marginMs && calmSeconds >= MIN_CALM_SECONDS
                && chance() < CHANCE;
    }

    /** The chance that the line holds this much in a window by itself. */
    private double chance() {
        double usual = calmHeld + PRIOR_HOLD_SECONDS;
        double hold = (calmSquares + PRIOR_HOLD_SECONDS * PRIOR_HOLD_SECONDS + squares) / (usual + held);
        double known = calmSeconds + PRIOR_SECONDS;
        return chanceOf((int) (held / hold), usual / hold, known / (known + WINDOW_SECONDS));
    }

    /** P(X >= n) for X negative binomial: failures before the {@code r}th success, each with chance {@code p}. */
    static double chanceOf(int n, double r, double p) {
        double term = Math.pow(p, r);
        double fewer = 0.0D;
        for (int k = 0; k < n; k++) {
            fewer += term;
            term *= (k + r) / (k + 1) * (1.0D - p);
        }
        return Math.max(0.0D, 1.0D - fewer);
    }

    double heldMs() {
        return held * 1000.0D;
    }

    int holds() {
        return holds;
    }

    /** What the line holds in a window by itself, on average. */
    double usualMs() {
        return (calmHeld + PRIOR_HOLD_SECONDS) / (calmSeconds + PRIOR_SECONDS) * WINDOW_SECONDS * 1000.0D;
    }
}
