package com.rajozost.anticheat.core.util;

/**
 * Time stamps ({@code System.nanoTime()}) of something that may not have happened yet. "Never" cannot take part in a
 * subtraction: {@code now - Long.MIN_VALUE} overflows to a negative number, which reads as "just now" for good.
 */
public final class Stamps {

    /** The stamp of something that has not happened. */
    public static final long NEVER = Long.MIN_VALUE;

    private Stamps() {
    }

    /** It happened, less than {@code window} before {@code now}. */
    public static boolean within(long stamp, long now, long window) {
        return stamp != NEVER && now - stamp < window;
    }
}
