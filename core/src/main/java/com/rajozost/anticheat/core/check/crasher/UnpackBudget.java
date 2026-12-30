package com.rajozost.anticheat.core.check.crasher;

/**
 * CrasherH: what one connection may make the server unpack, counted before it does. A packet costs the bytes it unpacks to,
 * and never less than {@link #LEAST}, so a flood of tiny ones runs the budget out as well as a few huge ones. Measured
 * with the worst items a 1.8.8 server accepts: {@link #RATE} is about a hundredth of a network thread. For one thread.
 */
public final class UnpackBudget {

    /** Bytes a second: four times CrasherG's, which is above what a hand sends. */
    public static final double RATE = 524_288.0D;
    /** Bytes at once: what a client held back for half a minute, with a few of the largest books. */
    public static final double BURST = 2_097_152.0D;
    /** The cost of the smallest packet: 8,192 a second in a flood of them. */
    public static final int LEAST = 64;
    private static final double KILOBYTE = 1_024.0D;

    private final Bucket bytes = new Bucket(BURST);

    /** Whether a packet of {@code size} bytes fits. {@code margin}: kilobytes a second on top of {@link #RATE}. */
    public boolean take(long nanos, int size, double margin) {
        return bytes.take(nanos, RATE + margin * KILOBYTE, Math.max(LEAST, size));
    }

    /** Whether to report a failure now: once a second. */
    public boolean report(long nanos) {
        return bytes.report(nanos);
    }
}
