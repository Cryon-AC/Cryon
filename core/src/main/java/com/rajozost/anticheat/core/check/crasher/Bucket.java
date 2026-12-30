package com.rajozost.anticheat.core.check.crasher;

/** Token bucket; also counts failures per second so a flood reports once a second. */
final class Bucket {
    private static final long SECOND = 1_000_000_000L;

    private final double capacity;
    private double tokens;
    private long last = Long.MIN_VALUE;
    private long reportedAt = Long.MIN_VALUE;
    private int failed;

    Bucket(double capacity) {
        this.capacity = capacity;
        this.tokens = capacity;
    }

    boolean take(long nanos, double rate) {
        return take(nanos, rate, 1.0D);
    }

    /** Refills by {@code rate} per second and takes {@code cost} tokens; false (a failure) if too few are left. */
    boolean take(long nanos, double rate, double cost) {
        if (last != Long.MIN_VALUE && nanos > last) {
            tokens = Math.min(capacity, tokens + (nanos - last) * rate / SECOND);
        }
        last = Math.max(last, nanos);
        if (tokens >= cost) {
            tokens -= cost;
            return true;
        }
        failed++;
        return false;
    }

    boolean report(long nanos) {
        if (reportedAt != Long.MIN_VALUE && nanos - reportedAt < SECOND) {
            return false;
        }
        reportedAt = nanos;
        return true;
    }

    int takeFailed() {
        int f = failed;
        failed = 0;
        return f;
    }
}
