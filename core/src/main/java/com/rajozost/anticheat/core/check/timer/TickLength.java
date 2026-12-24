package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.latency.TickRate;

/** The shortest and longest tick the client may run: 50 ms unless a modern server's {@code /tick} says otherwise. */
final class TickLength {

    long shortest = TickRate.NORMAL_NANOS;
    long longest = TickRate.NORMAL_NANOS;

    /** {@code nanos} of 50 ms ticks in ticks of {@link #longest}. */
    long scaled(long nanos) {
        return longest == TickRate.NORMAL_NANOS ? nanos
                : nanos / TickRate.NORMAL_NANOS * longest + nanos % TickRate.NORMAL_NANOS * longest / TickRate.NORMAL_NANOS;
    }
}
