package com.rajozost.anticheat.core.latency;

import java.util.Arrays;

/**
 * The fastest and the slowest transaction round trip of each of the last {@value #SECONDS} s: what the connection can do
 * when nothing holds packets back, and whether that changed all at once. O(1) per answer, O({@value #SECONDS}) per ask (the
 * floor: once a second), no allocation.
 */
final class RoundTripSeconds {

    static final int SECONDS = 30;
    /** A step: of the last {@value #STEP_WINDOW} s, in {@value #LATE_SECONDS} even the fastest answer was late. */
    static final int STEP_WINDOW = 6;
    static final int LATE_SECONDS = 3;
    static final long LATE_NANOS = 60_000_000L;
    /** A ping that climbs has seconds between on time and late, a step only the one it falls into. */
    static final long ON_TIME_NANOS = 30_000_000L;
    static final int MAX_BETWEEN = 1;
    /** Lost segments spread the answers of a second more than this, a constant delay does not. */
    static final long STEADY_NANOS = 60_000_000L;
    private static final long SECOND = 1_000_000_000L;
    /** The second in progress, too: {@value #SECONDS} s back is in the one before the others. */
    private static final int SLOTS = SECONDS + 1;

    private final long[] seconds = new long[SLOTS];
    private final long[] fastest = new long[SLOTS];
    private final long[] slowest = new long[SLOTS];
    /** The floor of the second it was last asked for. */
    private long floorSecond = Long.MIN_VALUE;
    private long floor;

    RoundTripSeconds() {
        Arrays.fill(seconds, Long.MIN_VALUE);
    }

    void add(long rtt, long nanos) {
        long second = Math.floorDiv(nanos, SECOND);
        int slot = slot(second);
        if (seconds[slot] != second) {
            seconds[slot] = second;
            fastest[slot] = rtt;
            slowest[slot] = rtt;
        } else {
            fastest[slot] = Math.min(fastest[slot], rtt);
            slowest[slot] = Math.max(slowest[slot], rtt);
        }
        if (second == floorSecond) {
            floor = floor < 0 ? rtt : Math.min(floor, rtt);
        }
    }

    private static int slot(long second) {
        return (int) Math.floorMod(second, (long) SLOTS);
    }

    private boolean recent(int slot, long second, int most) {
        long s = seconds[slot];
        return s != Long.MIN_VALUE && second - s < most && second >= s;
    }

    /** See {@link LatencyTracker#floorNanos}. */
    long floorNanos(long now) {
        long second = Math.floorDiv(now, SECOND);
        if (second != floorSecond) {
            floorSecond = second;
            floor = -1;
            for (int i = 0; i < SLOTS; i++) {
                if (recent(i, second, SLOTS) && (floor < 0 || fastest[i] < floor)) {
                    floor = fastest[i];
                }
            }
        }
        return floor;
    }

    /** See {@link LatencyTracker#floorSpreadNanos}. */
    long floorSpreadNanos(long now, long floorNanos) {
        long second = Math.floorDiv(now, SECOND);
        long sum = 0;
        int count = 0;
        for (int i = 0; i < SLOTS; i++) {
            if (recent(i, second, SECONDS)) {
                sum += fastest[i] - floorNanos;
                count++;
            }
        }
        return count == 0 ? 0 : sum / count;
    }

    /** See {@link LatencyTracker#stepped}. */
    boolean stepped(long now, long floorNanos, boolean steady) {
        long second = Math.floorDiv(now, SECOND);
        int late = 0;
        int between = 0;
        // Not the second in progress: its answers are not all here.
        for (int back = 1; back < SECONDS; back++) {
            int slot = slot(second - back);
            if (seconds[slot] != second - back) {
                continue;
            }
            long above = fastest[slot] - floorNanos;
            if (above > ON_TIME_NANOS && above < LATE_NANOS) {
                between++;
            } else if (back <= STEP_WINDOW && above >= LATE_NANOS
                    && !(steady && slowest[slot] - fastest[slot] > STEADY_NANOS)) {
                late++;
            }
        }
        return late >= LATE_SECONDS && between <= MAX_BETWEEN;
    }
}
