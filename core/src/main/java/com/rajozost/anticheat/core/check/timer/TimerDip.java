package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.latency.FreezeDip;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What {@code Minecraft.Timer} loses after a freeze, up to 1.12.1: it runs slow ({@link FreezeDip}) and loses less than
 * 1 s in total (client reference M6). Each gap that may be such a freeze allows {@link #ALLOWANCE_NANOS}, spent at most
 * {@link #RATE_FACTOR} times as fast as the modelled dip loses time, so a slow timer right after a freeze is not hidden
 * by the whole second.
 */
final class TimerDip {

    private static final long ALLOWANCE_NANOS = 1_000_000_000L;
    /** What a timer that runs slow by a share loses until it runs right again: that share of this. */
    private static final double WHOLE_NANOS = 5.0D * ALLOWANCE_NANOS;
    /** The adjustment recovers 20% per second; after 30 s less than 0.2% of the dip is left. */
    private static final long LIFETIME_NANOS = 30_000_000_000L;
    /** The dip is at most 20% slow (ticks about 62 ms apart); ticks this far apart are a slow timer. */
    private static final long TICK_GAP_NANOS = 500_000_000L;
    /** Highest slowdown share the model grants (many freezes in a row). */
    private static final double MOST = 0.9D;
    private static final double RATE_FACTOR = 2.0D;

    private final FreezeDip dip = new FreezeDip(0L);
    private long allowance;
    private long until;

    /** A freeze of unknown length ended at {@code nanos}. */
    void afterFreeze(int protocol, long nanos) {
        begins(protocol, nanos, nanos);
        if (!Protocols.steadyTimer(protocol)) {
            dip.froze(nanos);
        }
    }

    /** The client may have stood still for {@code still} until {@code nanos}. */
    void afterGap(int protocol, long nanos, long still) {
        begins(protocol, nanos, nanos - still);
        if (!Protocols.steadyTimer(protocol)) {
            dip.froze(nanos, still);
        }
    }

    /** What earlier freezes, up to {@code since}, left is no more than their dip can still lose. */
    private void begins(int protocol, long nanos, long since) {
        until = nanos + LIFETIME_NANOS;
        if (!Protocols.steadyTimer(protocol)) {
            long left = Math.round(RATE_FACTOR * WHOLE_NANOS * dip.share(since));
            allowance = Math.min(allowance, left) + ALLOWANCE_NANOS;
        }
    }

    boolean over(long nanos) {
        return nanos - until > 0L;
    }

    /** Takes from the allowance what the dip explains of {@code lost}; down to zero, not just to the margin. */
    long absorbs(long nanos, long tickGap, long lost) {
        if (over(nanos)) {
            allowance = 0L;
        }
        if (lost <= 0L || allowance == 0L || tickGap >= TICK_GAP_NANOS) {
            return 0L;
        }
        double slow = Math.min(MOST, dip.share(nanos));
        long rate = Math.round(TickRate.NORMAL_NANOS * RATE_FACTOR * slow / (1.0D - slow));
        long used = Math.min(Math.min(allowance, rate), lost);
        allowance -= used;
        return used;
    }
}
