package com.rajozost.anticheat.core.latency;

/**
 * How slow {@code Minecraft.Timer} may run after a freeze, up to 1.12.1. A frame more than 1 s after the previous one
 * skips the timer's clock sync bookkeeping, so the next sync, up to 1 s later, measures {@code 1 s / (1 s + freeze)} and
 * moves {@code timeSyncAdjustment} a fifth of the way there; each sync after it moves it a fifth of the way back (client
 * reference M6). The client then legitimately ticks up to 20 % slow for some seconds.
 */
public final class FreezeDip {

    /** Tick gap (arrival time) treated as a possible freeze over 1 s; lower than 1 s for uplink jitter. */
    public static final long GAP_NANOS = 800_000_000L;
    /** The timer syncs once this much time was measured. */
    private static final long SYNC_NANOS = 1_000_000_000L;
    /** The first sync comes up to one interval after the freeze, and what it sets holds for another. */
    public static final long HELD_NANOS = 2L * SYNC_NANOS;
    /** Share of the way to the measured ratio one clock sync moves timeSyncAdjustment. */
    private static final double STEP = 0.2D;

    private final long held;
    /** Largest share the timer may run slow by after the freezes seen, until {@link #held} after {@link #at}. */
    private double share;
    private long at;

    /** {@code held}: how long after a freeze the dip is still whole: {@link #HELD_NANOS} never falls below vanilla's. */
    public FreezeDip(long held) {
        this.held = held;
    }

    /** A freeze of any length ended at {@code nanos}. */
    public void froze(long nanos) {
        dips(nanos, 1.0D, share(nanos));
    }

    /** No tick came for {@code gapNanos} until {@code nanos}: maybe a freeze, in which the timer did not recover. */
    public void froze(long nanos, long gapNanos) {
        double freeze = gapNanos + (double) (SYNC_NANOS - GAP_NANOS);
        dips(nanos, freeze / (freeze + SYNC_NANOS), share(nanos - gapNanos));
    }

    /** {@code lost}: the share of the time since the last sync that the next one does not measure. */
    private void dips(long nanos, double lost, double before) {
        share = STEP * lost + (1.0D - STEP) * before;
        at = nanos;
    }

    /** The largest share the timer runs slow by now, 0 without a freeze. */
    public double share(long nanos) {
        return share == 0.0D ? 0.0D : share * Math.pow(1.0D - STEP, Math.max(0L, nanos - at - held) / 1e9);
    }
}
