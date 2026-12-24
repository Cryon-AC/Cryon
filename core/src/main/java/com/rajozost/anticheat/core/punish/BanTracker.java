package com.rajozost.anticheat.core.punish;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.rating.CheckProfile;

import java.util.HashMap;
import java.util.Map;

/**
 * One player's auto-ban state (counters per check and the advanced score), kept per UUID across rejoins until it
 * has been idle for {@link BanRules#memoryMinutes}. Fed every flag from any network thread; synchronized, O(checks)
 * per flag in advanced mode, no allocation until a ban.
 */
public final class BanTracker {

    /** Why a player is banned. Allocated only when a ban is decided. */
    public static final class Verdict {
        public final CheckType trigger;
        /** Simple: the check's count. Advanced: the score, rounded. */
        public final int vl;
        /** Human-readable reason: the check and count, or the score and the checks that built it. */
        public final String summary;

        Verdict(CheckType trigger, int vl, String summary) {
            this.trigger = trigger;
            this.vl = vl;
            this.summary = summary;
        }
    }

    private static final CheckType[] TYPES = CheckType.values();
    private static final int CHECKS = TYPES.length;
    /**
     * Family index per check ordinal, for the combo bonus (fewer than 64 families). Those that judge the target's
     * position share one: a wrong position fails them all ({@link CheckProfile#judgesTargetPosition}).
     */
    private static final int[] FAMILY = new int[CHECKS];

    static {
        Map<String, Integer> index = new HashMap<>();
        for (CheckType t : TYPES) {
            String family = CheckProfile.judgesTargetPosition(t) ? "Reach" : t.family();
            Integer f = index.get(family);
            if (f == null) {
                f = index.size();
                index.put(family, f);
            }
            FAMILY[t.ordinal()] = f;
        }
        if (index.size() > 64) {
            throw new IllegalStateException("more than 64 check families");
        }
    }

    /** A check counts as present in the score from this many points (the combo bonus). */
    private static final double PRESENT = 1.0D;

    private final int[] counts = new int[CHECKS];
    private final double[] points = new double[CHECKS];
    private double score;
    private long scoreNanos;
    private long lastNanos;
    private boolean active;
    private int bans;

    /**
     * Any thread, for every flag ({@code confirmed} or not). Returns a verdict when this flag reaches the rules' ban
     * limit; the state is then reset so the next ban needs a full count again.
     */
    public synchronized Verdict record(CheckType type, boolean confirmed, long nanos, BanRules rules) {
        if (active && nanos - lastNanos > rules.memoryNanos) {
            clear();
        }
        active = true;
        lastNanos = nanos;
        int i = type.ordinal();
        if (rules.mode == BanRules.Mode.SIMPLE) {
            if (!confirmed && !rules.countFlags) {
                return null;
            }
            int n = ++counts[i];
            int limit = rules.banVl(type);
            if (limit > 0 && n >= limit) {
                bans++;
                clear();
                return new Verdict(type, n, Check.label(type) + " " + n + (rules.countFlags ? " flags" : " VL"));
            }
            return null;
        }
        if (confirmed) {
            counts[i]++;
        }
        double base = rules.weight(type) * (confirmed ? 1.0D : rules.flagFactor);
        if (!(base > 0.0D)) {
            return null;
        }
        decay(nanos, rules);
        long others = 0L;
        int family = FAMILY[i];
        for (int j = 0; j < CHECKS; j++) {
            if (points[j] >= PRESENT && FAMILY[j] != family) {
                others |= 1L << FAMILY[j];
            }
        }
        double add = base * (1.0D + rules.comboBonus * Math.min(3, Long.bitCount(others)));
        points[i] += add;
        score += add;
        // Rounded as shown, so four exact violations within seconds make 100 despite the decay between them.
        if (score + 0.5D >= rules.banScore) {
            int vl = (int) Math.round(score);
            String summary = summary();
            bans++;
            clear();
            return new Verdict(type, vl, summary);
        }
        return null;
    }

    private void decay(long nanos, BanRules rules) {
        long dt = nanos - scoreNanos;
        scoreNanos = nanos;
        if (dt <= 0L || score == 0.0D) {
            return;
        }
        double f = Math.pow(0.5D, dt / (double) rules.halfLifeNanos);
        score *= f;
        for (int j = 0; j < CHECKS; j++) {
            points[j] *= f;
        }
    }

    /** Score and the checks behind it, largest first (up to 4), e.g. {@code score 104: Reach (A) 60, Aim (AimP) 44}. */
    private String summary() {
        StringBuilder b = new StringBuilder("score ").append(Math.round(score)).append(':');
        boolean[] used = new boolean[CHECKS];
        for (int k = 0; k < 4; k++) {
            int best = -1;
            for (int j = 0; j < CHECKS; j++) {
                if (!used[j] && points[j] >= PRESENT && (best < 0 || points[j] > points[best])) {
                    best = j;
                }
            }
            if (best < 0) {
                break;
            }
            used[best] = true;
            b.append(k == 0 ? " " : ", ").append(Check.label(TYPES[best])).append(' ').append(Math.round(points[best]));
        }
        return b.toString();
    }

    private void clear() {
        for (int j = 0; j < CHECKS; j++) {
            counts[j] = 0;
            points[j] = 0.0D;
        }
        score = 0.0D;
        active = false;
    }

    /** The simple-mode count of {@code type} (confirmed violations, or flags with {@code count-flags}). */
    public synchronized int count(CheckType type) {
        return counts[type.ordinal()];
    }

    /** The advanced score as of {@code nanos} (decayed, not stored). */
    public synchronized double score(long nanos, BanRules rules) {
        if (!active || nanos - lastNanos > rules.memoryNanos) {
            return 0.0D;
        }
        long dt = Math.max(0L, nanos - scoreNanos);
        return score * Math.pow(0.5D, dt / (double) rules.halfLifeNanos);
    }

    /** Auto-bans decided by this tracker since the server started. */
    public synchronized int bans() {
        return bans;
    }

    /**
     * True when nothing is left to remember: safe to drop for an offline player. Earlier bans are then forgotten here;
     * escalation reads them from the history.
     */
    public synchronized boolean idle(long nanos, BanRules rules) {
        return nanos - lastNanos > rules.memoryNanos;
    }
}
