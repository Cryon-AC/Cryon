package com.rajozost.anticheat.core.strictness;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.rating.CheatRating;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * Adaptive strictness of one player (F9): the checks' settings tighten in {@link #STEPS} steps as the player looks more
 * suspicious, and start later for a player with a long clean history. See {@code docs/checks/adaptive.md}.
 *
 * <p>Suspicion of a check family, 0-1: the highest of
 * <ul>
 *   <li>the cheat rating <em>without that family's own flags</em> ({@link CheatRating#withoutEach}): a check is made
 *   stricter by other, independent checks only, never by its own failures;</li>
 *   <li>the stored history: the highest rating of earlier sessions, halved every {@code history-half-life-days}, at
 *   most {@code history-cap};</li>
 *   <li>a ShiftA failure (a cheat switched on): {@code shift-boost}, halved every rating half-life.</li>
 * </ul>
 * Level = (suspicion - start) / (full - start), 0-1, rounded down to a step; {@code start} is raised by
 * {@code clean-bonus} for a clean history. A family at step 0 has exactly the configured settings, so every player
 * the rating calls clean (below 25 %) is judged as before.
 *
 * <p>{@link #config()} is what this player's checks read instead of the server's config: a volatile read and an
 * identity compare, no allocation. {@link #update} recomputes the steps (on each flag and once a second) and builds a
 * new config only when a step changed. Thread-safe.
 */
public final class AdaptiveStrictness {

    /** Steps between the configured settings (0) and the strictest (STEPS). */
    public static final int STEPS = 4;

    private static final int FAMILIES = CheatRating.families();
    private static final CheckType[] TYPES = CheckType.values();
    private static final double LN2 = Math.log(2.0D);
    private static final double DAY_MILLIS = 86_400_000.0D;

    private final Supplier<CheckConfig> base;
    private final StrictnessPolicy policy;
    private final double[] without = new double[FAMILIES];
    private final byte[] familyStep = new byte[FAMILIES];
    private final byte[] typeStep = new byte[TYPES.length];
    private volatile View view;
    /** {@link #familyStep} when {@link #view} was built (guarded by {@code this}). */
    private byte[] builtSteps;
    private double prior;
    private boolean clean;
    private long shiftAt = Long.MIN_VALUE;
    private volatile int maxStep;
    private volatile double rating;

    private static final class View {
        final CheckConfig base;
        final StrictnessSettings settings;
        final CheckConfig config;

        View(CheckConfig base, StrictnessSettings settings, CheckConfig config) {
            this.base = base;
            this.settings = settings;
            this.config = config;
        }
    }

    public AdaptiveStrictness(Supplier<CheckConfig> base, StrictnessPolicy policy) {
        this.base = base;
        this.policy = policy;
    }

    /** This player's settings for every check: the server's config, tightened per family. Any thread. */
    public CheckConfig config() {
        CheckConfig b = base.get();
        View v = view;
        if (v != null && v.base == b && v.settings == policy.settings()) {
            return v.config;
        }
        return rebuild(b);
    }

    /** This player's settings of one check. */
    public CheckSettings get(CheckType type) {
        return config().get(type);
    }

    /**
     * From the stored history on join: the highest earlier rating (percent) and how many days ago, and whether the
     * player has {@code clean-sessions}+ stored sessions without a confirmed flag.
     */
    public synchronized void setHistory(int peakRating, double daysAgo, boolean clean) {
        StrictnessSettings s = policy.settings();
        double p = peakRating <= 0 ? 0.0D
                : peakRating / 100.0D * Math.exp(-LN2 * Math.max(0.0D, daysAgo) / s.historyHalfLifeDays);
        this.prior = Math.min(s.historyCap, p);
        this.clean = clean && peakRating < 20;
    }

    /** As {@link #setHistory(int, double, boolean)}, with the peak's time in epoch millis. */
    public void setHistory(int peakRating, long peakMillis, long nowMillis, boolean clean) {
        setHistory(peakRating, peakMillis <= 0L ? 0.0D : (nowMillis - peakMillis) / DAY_MILLIS, clean);
    }

    /** A ShiftA failure at {@code now}: suspicion {@code shift-boost} for every family, halving like the rating. */
    public synchronized void shift(long now) {
        shiftAt = now;
    }

    /**
     * Recomputes every family's step from the rating (call after each flag and about once a second, any thread).
     * O(families x families with evidence), allocates only when a step changed.
     */
    public void update(CheatRating rating, long now, long halfLifeNanos) {
        StrictnessSettings s = policy.settings();
        if (!s.enabled) {
            return;
        }
        boolean changed;
        synchronized (this) {
            this.rating = rating.withoutEach(now, halfLifeNanos, without);
            double start = s.start + (clean ? s.cleanBonus : 0.0D);
            double span = s.full - start;
            double floor = prior;
            if (shiftAt != Long.MIN_VALUE && s.shiftBoost > 0.0D) {
                long age = Math.max(0L, now - shiftAt);
                floor = Math.max(floor, s.shiftBoost * Math.exp(-LN2 * age / (double) Math.max(1L, halfLifeNanos)));
            }
            changed = false;
            int max = 0;
            for (int f = 0; f < FAMILIES; f++) {
                double suspicion = Math.max(without[f], floor);
                int step = span <= 0.0D ? 0 : (int) Math.floor(clamp((suspicion - start) / span) * STEPS + 1e-9);
                if (step != familyStep[f]) {
                    familyStep[f] = (byte) step;
                    changed = true;
                }
                max = Math.max(max, step);
            }
            maxStep = max;
        }
        if (changed) {
            rebuild(base.get());
        }
    }

    private synchronized CheckConfig rebuild(CheckConfig b) {
        StrictnessSettings s = policy.settings();
        View v = view;
        if (v != null && v.base == b && v.settings == s && !dirtySteps()) {
            return v.config;
        }
        CheckConfig c;
        if (!s.enabled) {
            c = b;
        } else {
            for (CheckType t : TYPES) {
                typeStep[t.ordinal()] = familyStep[CheatRating.family(t)];
            }
            c = CheckConfig.composed(policy.variants(b, s), typeStep);
        }
        builtSteps = familyStep.clone();
        view = new View(b, s, c);
        return c;
    }

    private boolean dirtySteps() {
        return builtSteps == null || !Arrays.equals(builtSteps, familyStep);
    }

    /** The highest step of any family (0 = configured settings everywhere), for {@code /ac info}. */
    public int maxStep() {
        return maxStep;
    }

    /** The step a check's family is judged at. */
    public synchronized int step(CheckType type) {
        return familyStep[CheatRating.family(type)];
    }

    /** The rating (0-1) at the last {@link #update}. */
    public double rating() {
        return rating;
    }

    /** Suspicion from the stored history (0-1). */
    public synchronized double prior() {
        return prior;
    }

    public synchronized boolean clean() {
        return clean;
    }

    private static double clamp(double v) {
        return v <= 0.0D ? 0.0D : Math.min(1.0D, v);
    }
}
