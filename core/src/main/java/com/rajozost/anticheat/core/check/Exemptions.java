package com.rajozost.anticheat.core.check;

import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * One player's checks that are off for a moment because another plugin asked ({@code CryonApi.exempt}): the player's
 * settings with the rules of those checks disabled. Any thread. Without an exemption {@link #config} costs one volatile
 * read; only a new or ended exemption (or a changed config during one) allocates.
 */
public final class Exemptions {

    private final Supplier<CheckConfig> base;
    private final LongSupplier clock;
    /** Per {@link Check} ordinal: when its exemption ends, if its bit in {@link #exempt} is set. Guarded by this. */
    private final long[] ends = new long[Check.values().length];
    private long exempt;
    /** Null while no check is exempt. */
    private volatile View view;

    private static final class View {
        final CheckConfig base;
        final CheckConfig config;
        final long exempt;
        /** When the first of the exemptions ends. */
        final long until;

        View(CheckConfig base, CheckConfig config, long exempt, long until) {
            this.base = base;
            this.config = config;
            this.exempt = exempt;
            this.until = until;
        }
    }

    public Exemptions(Supplier<CheckConfig> base, LongSupplier clock) {
        this.base = base;
        this.clock = clock;
    }

    /** The player's settings right now. */
    public CheckConfig config() {
        CheckConfig b = base.get();
        View v = current(b);
        return v == null ? b : v.config;
    }

    /** Whether {@code rule} may not judge the player right now. */
    public boolean covers(CheckType rule) {
        if (view == null) {
            return false;
        }
        View v = current(base.get());
        return v != null && (v.exempt & bit(Check.of(rule))) != 0L;
    }

    /** Turns {@code check} off for the next {@code nanos}; never shortens an exemption that runs. */
    public synchronized void exempt(Check check, long nanos) {
        long end = clock.getAsLong() + nanos;
        int i = check.ordinal();
        if ((exempt & bit(check)) == 0L || end - ends[i] > 0L) {
            ends[i] = end;
            exempt |= bit(check);
            rebuild(base.get());
        }
    }

    private View current(CheckConfig b) {
        View v = view;
        if (v == null || v.base == b && clock.getAsLong() - v.until < 0L) {
            return v;
        }
        return rebuild(b);
    }

    private synchronized View rebuild(CheckConfig b) {
        long now = clock.getAsLong();
        long first = Long.MAX_VALUE;
        CheckConfig c = b;
        for (Check check : Check.values()) {
            if ((exempt & bit(check)) == 0L) {
                continue;
            }
            long left = ends[check.ordinal()] - now;
            if (left <= 0L) {
                exempt &= ~bit(check);
                continue;
            }
            first = Math.min(first, left);
            for (CheckType rule : check.rules()) {
                c = c.with(rule, c.get(rule).withEnabled(false));
            }
        }
        View v = exempt == 0L ? null : new View(b, c, exempt, now + first);
        view = v;
        return v;
    }

    private static long bit(Check check) {
        return 1L << check.ordinal();
    }
}
