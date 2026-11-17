package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;

import java.util.HashMap;
import java.util.Map;

/**
 * One player's cheat rating: how sure the anti-cheat is that the player cheats, 0-100 %, for staff (alerts,
 * {@code /ac info}, {@code /ac lookup}). Never a verdict and never used for punishment.
 *
 * <h2>Model</h2>
 * Each flag adds evidence to its check family: {@code reliability * (confirmed ? 1 : 0.2) * severity * link}, where
 * reliability is how close the check is to proof ({@link CheckProfile#reliability}), severity how far the flag went
 * beyond the limit ({@link Severity}) and link how much a lagging or unstable connection may explain it
 * ({@link LinkQuality#factor}). A family's share is {@code cap * (1 - e^(-evidence / 1.5))}, so one family of a weak
 * check never passes its cap however often it flags. Families are combined as independent evidence:
 * {@code 1 - product(1 - share)}. All evidence halves every half-life, so a player who stops flagging drops back.
 *
 * <p>Any thread (flags come from network threads and the main thread); synchronized, O(families) per flag, no
 * allocation except {@link #breakdown}.
 */
public final class CheatRating {

    private static final CheckType[] TYPES = CheckType.values();
    private static final int[] FAMILY = new int[TYPES.length];
    private static final String[] FAMILY_NAME;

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
    }

    /** Evidence at which a family reaches 1 - 1/e (63 %) of its cap. */
    static final double SCALE = 1.5D;
    /** An unconfirmed flag (buffer below threshold) counts this much of a confirmed one. */
    static final double UNCONFIRMED = 0.2D;
    /** Tiers for the rising alert, in percent. */
    private static final int[] TIERS = {50, 80, 95};
    /** Timer speed is measured over windows of this length (the current and the previous one). */
    static final long TIMER_WINDOW_NANOS = 2_000_000_000L;

    private final double[] evidence = new double[FAMILY_NAME.length];
    private final double[] cap = new double[FAMILY_NAME.length];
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
     * Adds one flag and returns the rating after it, in percent. {@code linkFactor} is
     * {@link LinkQuality#factor} (1 if unknown).
     */
    public synchronized int record(CheckType type, boolean confirmed, Severity severity, double linkFactor,
                                   long now, long halfLifeNanos) {
        decay(now, halfLifeNanos);
        int f = FAMILY[type.ordinal()];
        evidence[f] += CheckProfile.reliability(type) * (confirmed ? 1.0D : UNCONFIRMED) * severity.factor
                * Math.max(0.0D, Math.min(1.0D, linkFactor));
        cap[f] = Math.max(cap[f], CheckProfile.cap(type));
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
            b.append(k == 0 ? "" : ", ").append(FAMILY_NAME[best]).append(' ')
                    .append(Math.round(share(best) * 100.0D)).append('%');
        }
        return b.toString();
    }

    private double share(int f) {
        return evidence[f] <= 0.0D ? 0.0D : cap[f] * (1.0D - Math.exp(-evidence[f] / SCALE));
    }

    private int percent() {
        double clean = 1.0D;
        for (int f = 0; f < evidence.length; f++) {
            if (evidence[f] > 0.0D) {
                clean *= 1.0D - share(f);
            }
        }
        return (int) Math.round((1.0D - clean) * 100.0D);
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
        return percent >= 95 ? "næsten sikker snyd" : percent >= 80 ? "sandsynlig snyd"
                : percent >= 50 ? "mistænkelig" : percent >= 20 ? "lidt mistænkelig" : "ren";
    }
}
