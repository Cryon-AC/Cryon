package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What {@code Minecraft.Timer} loses after a freeze, up to 1.12.1. A frame more than 1 s after the previous one skips
 * the timer's clock sync bookkeeping, so the next sync measures a ratio across the freeze and pulls
 * {@code timeSyncAdjustment} down by up to 20 %; it recovers by a fifth per second. The client then legitimately runs
 * slow and loses less than 1 s in total (client reference M6). Each gap that may be such a freeze allows
 * {@link #ALLOWANCE_NANOS}, spent at most {@link #RATE_FACTOR} times as fast as the modelled dip loses time, so a slow
 * timer right after a freeze is not hidden by the whole second.
 */
final class TimerDip {

    /** Tick gap (arrival time) treated as a possible freeze over 1 s; lower than 1 s for uplink jitter. */
    static final long FREEZE_GAP_NANOS = 800_000_000L;
    private static final long ALLOWANCE_NANOS = 1_000_000_000L;
    private static final long MAX_ALLOWANCE_NANOS = 2_000_000_000L;
    /** The adjustment recovers 20% per second; after 30 s less than 0.2% of the dip is left. */
    private static final long LIFETIME_NANOS = 30_000_000_000L;
    /** The dip is at most 20% slow (ticks about 62 ms apart); ticks this far apart are a slow timer. */
    private static final long TICK_GAP_NANOS = 500_000_000L;
    /** Share of the way to zero one clock sync across a freeze moves timeSyncAdjustment (and back, per second). */
    private static final double STEP = 0.2D;
    /** Highest slowdown share the model grants (many freezes in a row). */
    private static final double MOST = 0.9D;
    private static final double RATE_FACTOR = 2.0D;

    private long allowance;
    private long until;
    /** Largest share the timer may run slow by after the freezes seen, as of {@link #at}. */
    private double share;
    private long at;

    void afterGap(int protocol, long nanos) {
        until = nanos + LIFETIME_NANOS;
        if (!Protocols.steadyTimer(protocol)) {
            allowance = Math.min(MAX_ALLOWANCE_NANOS, allowance + ALLOWANCE_NANOS);
            share = STEP + (1.0D - STEP) * shareNow(nanos);
            at = nanos;
        }
    }

    boolean over(long nanos) {
        return nanos - until > 0L;
    }

    private double shareNow(long nanos) {
        return share == 0.0D ? 0.0D : share * Math.pow(1.0D - STEP, (nanos - at) / 1e9);
    }

    /** Takes from the allowance what the dip explains of {@code lost}; down to zero, not just to the margin. */
    long absorbs(long nanos, long tickGap, long lost) {
        if (over(nanos)) {
            allowance = 0L;
        }
        if (lost <= 0L || allowance == 0L || tickGap >= TICK_GAP_NANOS) {
            return 0L;
        }
        double slow = Math.min(MOST, shareNow(nanos));
        long rate = Math.round(TickRate.NORMAL_NANOS * RATE_FACTOR * slow / (1.0D - slow));
        long used = Math.min(Math.min(allowance, rate), lost);
        allowance -= used;
        return used;
    }
}
