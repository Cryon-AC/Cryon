package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;

import java.util.HashMap;
import java.util.Map;

/**
 * One player's cheat rating: how sure the anti-cheat is that the player cheats, 0-100 %, for staff (alerts,
 * {@code /ac info}, {@code /ac lookup}). Never a verdict and never used for punishment. The trust of one flag is
 * {@link CheckProfile#flagTrust}; this combines the flags.
 *
 * <h2>Model</h2>
 * Each flag adds its trust ({@code confirmed ? 1 : 0.3} of it) as evidence to its check family, kept apart for proven
 * and for test checks ({@link CheckProfile.Tier}). A family's share is {@code cap * (1 - e^(-evidence / 3))}: one
 * family alone never passes its tier's cap (proof 75 %, validated 60 %, test 35 %) however often it flags. Proven
 * families combine as independent evidence, {@code 1 - product(1 - share)}; test families together add at most 50 %.
 * Families that judge the target's position (Reach, Hitbox, Misplace) count as one: the largest share of them.
 * Above 85 % needs two proven families at 40 %+ each: high only when independent, measured checks agree. All evidence
 * halves every half-life, so a player who stops flagging drops back.
 *
 * <p>Any thread (flags come from network threads and the main thread); synchronized, O(families) per flag, no
 * allocation except {@link #breakdown}.
 */
public final class CheatRating {

    private static final CheckType[] TYPES = CheckType.values();
    private static final int[] FAMILY = new int[TYPES.length];
    private static final String[] FAMILY_NAME;
    /** Families that fail together from one wrong target position ({@link CheckProfile#judgesTargetPosition}). */
    private static final boolean[] TARGET;

    static {
        Map<String, Integer> index = new HashMap<>();
        for (CheckType t : TYPES) {
            Integer f = index.get(t.family());
            if (f == null) {
                f = index.size();
                index.put(t.family(), f);
            }
            FAMILY[t.ordinal()] = f;
        }
        FAMILY_NAME = new String[index.size()];
        for (Map.Entry<String, Integer> e : index.entrySet()) {
            FAMILY_NAME[e.getValue()] = e.getKey();
        }
        TARGET = new boolean[index.size()];
        for (CheckType t : TYPES) {
            TARGET[FAMILY[t.ordinal()]] = CheckProfile.judgesTargetPosition(t);
        }
    }

    /** Evidence at which a family reaches 1 - 1/e (63 %) of its cap. */
    static final double SCALE = 3.0D;
    /** An unconfirmed flag (buffer below threshold) counts this much of a confirmed one. */
    static final double UNCONFIRMED = 0.3D;
    /** Test checks together never add more than this. */
    static final double TEST_MAX = 0.5D;
    /** Without two proven families at {@link #STRONG_SHARE} the rating stays at or below this. */
    static final double SINGLE_MAX = 0.85D;
    static final double STRONG_SHARE = 0.4D;
    /** Tiers for the rising alert, in percent. */
    private static final int[] TIERS = {50, 80, 95};
    /** Timer speed is measured over windows of this length (the current and the previous one). */
    static final long TIMER_WINDOW_NANOS = 2_000_000_000L;

    // Index family * 2 for proven/validated checks, family * 2 + 1 for test checks.
    private final double[] evidence = new double[FAMILY_NAME.length * 2];
    private final double[] cap = new double[FAMILY_NAME.length * 2];
    private long decayedAt;
    private boolean active;
    private int tier;
    private int peak;
    // TimerA (0) and TimerB (1): flags in the current window and in the previous one.
    private final long[] windowStart = new long[2];
    private final int[] windowCount = new int[2];
    private final int[] previousCount = new int[2];
    private final boolean[] windowed = new boolean[2];

    /**
     * Records a TimerA/TimerB flag and returns the estimated client speed (1.0 = vanilla). Each flag is one tick
     * beyond (TimerA) or short of (TimerB) 20 per second, so flags per second / 20 is how far off the clock runs.
     */
    public synchronized double timerSpeed(CheckType type, long now) {
        int i = type == CheckType.TIMER_B ? 1 : 0;
        if (!windowed[i] || now - windowStart[i] >= 2 * TIMER_WINDOW_NANOS) {
            previousCount[i] = 0;
            windowStart[i] = now;
            windowCount[i] = 0;
            windowed[i] = true;
        } else if (now - windowStart[i] >= TIMER_WINDOW_NANOS) {
            previousCount[i] = windowCount[i];
            windowStart[i] += TIMER_WINDOW_NANOS;
            windowCount[i] = 0;
        }
        windowCount[i]++;
        double seconds = (TIMER_WINDOW_NANOS + (now - windowStart[i])) / 1e9;
        double perSecond = (previousCount[i] + windowCount[i]) / seconds;
        double off = perSecond / 20.0D;
        return i == 0 ? 1.0D + off : Math.max(0.0D, 1.0D - off);
    }

    /**
     * Adds one flag of trust {@code trust} ({@link CheckProfile#flagTrust}) and returns the rating after it, in
     * percent.
     */
    public synchronized int record(CheckType type, boolean confirmed, double trust, long now, long halfLifeNanos) {
        decay(now, halfLifeNanos);
        CheckProfile.Tier tier = CheckProfile.tier(type);
        int f = FAMILY[type.ordinal()] * 2 + (tier == CheckProfile.Tier.TEST ? 1 : 0);
        evidence[f] += Math.max(0.0D, trust) * (confirmed ? 1.0D : UNCONFIRMED);
        cap[f] = Math.max(cap[f], tier.cap);
        active = true;
        int p = percent();
        peak = Math.max(peak, p);
        return p;
    }

    /**
     * After {@link #record}: the tier (50, 80 or 95 %) the rating has just risen to, once per tier until the rating
     * falls below it again; 0 if none.
     */
    public synchronized int risenTier(int percent) {
        int reached = 0;
        for (int t = TIERS.length - 1; t >= 0; t--) {
            if (percent >= TIERS[t]) {
                reached = t + 1;
                break;
            }
        }
        int previous = tier;
        tier = reached;
        return reached > previous ? TIERS[reached - 1] : 0;
    }

    /** The rating now, in percent (decayed). */
    public synchronized int percent(long now, long halfLifeNanos) {
        decay(now, halfLifeNanos);
        return percent();
    }

    /** The highest rating reached since this tracker was made. */
    public synchronized int peak() {
        return peak;
    }

    /** True when nothing worth keeping is left (below 1 %): safe to drop for an offline player. */
    public synchronized boolean negligible(long now, long halfLifeNanos) {
        decay(now, halfLifeNanos);
        return percent() < 1;
    }

    /** The families behind the rating, largest first (up to 4), e.g. {@code Reach 72%, KillAura 40%}. */
    public synchronized String breakdown(long now, long halfLifeNanos) {
        decay(now, halfLifeNanos);
        StringBuilder b = new StringBuilder();
        boolean[] used = new boolean[evidence.length];
        for (int k = 0; k < 4; k++) {
            int best = -1;
            for (int f = 0; f < evidence.length; f++) {
                if (!used[f] && share(f) >= 0.01D && (best < 0 || share(f) > share(best))) {
                    best = f;
                }
            }
            if (best < 0) {
                break;
            }
            used[best] = true;
            b.append(k == 0 ? "" : ", ").append(FAMILY_NAME[best / 2]).append((best & 1) == 1 ? " [test] " : " ")
                    .append(Math.round(share(best) * 100.0D)).append('%');
        }
        return b.toString();
    }

    private double share(int f) {
        return evidence[f] <= 0.0D ? 0.0D : cap[f] * (1.0D - Math.exp(-evidence[f] / SCALE));
    }

    private int percent() {
        return (int) Math.round(rate(-1, true) * 100.0D);
    }

    /** Number of check families ({@link #family}'s range). */
    public static int families() {
        return FAMILY_NAME.length;
    }

    /** Index of a check's family, 0 to {@link #families()} - 1. */
    public static int family(CheckType type) {
        return FAMILY[type.ordinal()];
    }

    /**
     * The rating now (0-1) as if each family had no evidence of its own: {@code out[f]} for family {@code f}
     * ({@link #family}). Adaptive strictness reads it, so a check is made stricter only by other families' flags and
     * never feeds itself. Reach, Hitbox and Misplace count apart here: a tightened check stays within what legit play
     * measured, so a wrong target position costs nothing more. Returns the full rating (0-1). O(families x families
     * with evidence), no allocation.
     */
    public synchronized double withoutEach(long now, long halfLifeNanos, double[] out) {
        decay(now, halfLifeNanos);
        double full = rate(-1, false);
        for (int f = 0; f < FAMILY_NAME.length; f++) {
            out[f] = evidence[f * 2] > 0.0D || evidence[f * 2 + 1] > 0.0D ? rate(f, false) : full;
        }
        return rate(-1, true);
    }

    /**
     * The rating (0-1) with family {@code skip}'s evidence left out (-1: none left out); {@code oneTarget}: the
     * families that judge the target's position count as one.
     */
    private double rate(int skip, boolean oneTarget) {
        double proven = 1.0D;
        double test = 1.0D;
        int strong = 0;
        int target = strongestOnTarget();
        for (int f = 0; f < evidence.length; f++) {
            if (evidence[f] > 0.0D && f / 2 != skip && (!oneTarget || f == target || !TARGET[f / 2])) {
                double share = share(f);
                if ((f & 1) == 1) {
                    test *= 1.0D - share;
                } else {
                    proven *= 1.0D - share;
                    strong += share >= STRONG_SHARE ? 1 : 0;
                }
            }
        }
        double p = 1.0D - proven * (1.0D - Math.min(TEST_MAX, 1.0D - test));
        if (strong < 2) {
            p = Math.min(SINGLE_MAX, p);
        }
        return p;
    }

    /** The slot with the largest share among those that judge the target's position, or -1. */
    private int strongestOnTarget() {
        int best = -1;
        for (int f = 0; f < evidence.length; f++) {
            if (TARGET[f / 2] && evidence[f] > 0.0D && (best < 0 || share(f) > share(best))) {
                best = f;
            }
        }
        return best;
    }

    private void decay(long now, long halfLifeNanos) {
        long dt = now - decayedAt;
        decayedAt = now;
        if (!active || dt <= 0L) {
            return;
        }
        double k = Math.pow(0.5D, dt / (double) Math.max(1L, halfLifeNanos));
        boolean any = false;
        for (int f = 0; f < evidence.length; f++) {
            evidence[f] *= k;
            if (evidence[f] < 1e-4D) {
                evidence[f] = 0.0D;
                cap[f] = 0.0D;
            } else {
                any = true;
            }
        }
        active = any;
    }

    /** Danish word for a rating in percent. */
    public static String verdict(int percent) {
        return percent >= 95 ? "almost certain cheat" : percent >= 80 ? "likely cheat"
                : percent >= 50 ? "suspicious" : percent >= 20 ? "slightly suspicious" : "clean";
    }
}
