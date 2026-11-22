package com.rajozost.anticheat.core.latency;

/**
 * PingSpoofC without a proxy: an upper bound of the kernel's smoothed TCP round trip to a directly connected client,
 * read from the {@code rto} column of {@code /proc/net/tcp} (pure Java, no native code, no {@code ss}).
 *
 * <p>Linux sets {@code icsk_rto = srtt + rttvar} ({@code __tcp_set_rto}), and {@code tcp_rtt_estimator} never lets
 * {@code rttvar} fall below {@code tcp_rto_min} (200 ms unless changed). The column prints the RTO in clock ticks of
 * 10 ms, rounded down ({@code jiffies_to_clock_t}). So {@code srtt < (ticks + 1) * 10 ms - rto_min}. Jitter (a larger
 * {@code rttvar}), a retransmission backoff and a socket without a sample yet (1 s) only make the bound larger, which
 * only hides a cheat. A column below {@code rto_min} proves a lower minimum (an {@code rto_min} route option); then
 * the bound is not known.
 */
public final class KernelRto {

    /** Linux {@code TCP_RTO_MIN}. */
    public static final long DEFAULT_RTO_MIN_NANOS = 200_000_000L;
    /** {@code USER_HZ}: the column's unit. */
    static final long TICK_NANOS = 10_000_000L;
    /** The column proves the minimum is lower than assumed. */
    public static final long LOWER_MIN = -2L;
    /** The row has no RTO column. */
    public static final long UNKNOWN = -1L;
    /** {@code /proc/net/tcp} field of the RTO (after sl, addresses, state, queues, timer, retransmits, uid, ...). */
    static final int RTO_FIELD = 12;

    private KernelRto() {
    }

    /** The upper bound of srtt in nanoseconds from the RTO column, or {@link #LOWER_MIN}. */
    public static long srttUpperNanos(long rtoTicks, long rtoMinNanos) {
        long rtoUpper = (rtoTicks + 1L) * TICK_NANOS;
        if (rtoUpper <= rtoMinNanos) {
            return LOWER_MIN;
        }
        return rtoUpper - rtoMinNanos;
    }

    /** The RTO column of one {@code /proc/net/tcp(6)} row split on whitespace, or {@link #UNKNOWN}. */
    public static long rtoTicks(String[] fields) {
        if (fields.length <= RTO_FIELD) {
            return UNKNOWN;
        }
        try {
            long ticks = Long.parseLong(fields[RTO_FIELD]);
            return ticks >= 0L ? ticks : UNKNOWN;
        } catch (NumberFormatException e) {
            return UNKNOWN;
        }
    }

    /** {@code tcp_rto_min_us} (Linux 6.11+) as nanoseconds, or the default when the value is missing or bad. */
    public static long rtoMinNanos(String sysctl) {
        if (sysctl == null) {
            return DEFAULT_RTO_MIN_NANOS;
        }
        try {
            long us = Long.parseLong(sysctl.trim());
            return us > 0L ? us * 1_000L : DEFAULT_RTO_MIN_NANOS;
        } catch (NumberFormatException e) {
            return DEFAULT_RTO_MIN_NANOS;
        }
    }
}
