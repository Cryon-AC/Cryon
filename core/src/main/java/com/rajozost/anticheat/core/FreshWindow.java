package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.CalmJitter;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/** How late a client may show server packets before its view counts as held back (BacktrackE's fresh view). */
final class FreshWindow {

    /**
     * Downlink jitter a fresh view allows on top of the floor at least: only updates written longer ago than floor +
     * this (or the player's own calm jitter, if larger) count as ones the client should already have shown.
     * Simulator (BacktrackWindowSimulationTest) and every legit trace with a floor of at most 80 ms: 0 hits outside.
     */
    static final long freshToleranceNanos = 30_000_000L;
    /**
     * Most a player's own calm jitter ({@link CalmJitter}) may widen the fresh view's cutoff beyond the floor, so a
     * client that holds packets while calm cannot open the window further. Also the most a slow line's window grows
     * while its calm jitter is unknown ({@link #highFloorUnknownWindowPerFloor}).
     */
    static final long maxCalmAllowanceNanos = 1_000_000_000L;
    /**
     * The window beyond the floor while the player's calm jitter is not known yet (fewer than 10 calm seconds in the
     * last minute, e.g. fighting right after joining): the benefit of the doubt for a lossy line (legit Clumsy Drop 4
     * %, delta002: a 185 ms retransmission hold in a fight). Not while every answer is late ({@link
     * LatencyTracker#stepped}): that is no lost segment, and the window is as for a line without jitter.
     */
    static final long unknownWindowNanos = 200_000_000L;
    /**
     * A floor above this is a slow line (or Clumsy), where holds grow with the round trip (TCP resends a lost segment
     * after a round trip plus its variance). Its window is at least {@link #highFloorWindowPerFloor} times the floor,
     * and while its calm jitter is unknown it grows from {@link #unknownWindowNanos} with the floor
     * ({@link #highFloorUnknownWindowPerFloor}). Until 2026-12-06 BacktrackE did not judge such lines at all, until
     * 2026-12-20 not before their calm jitter was known.
     */
    static final long highFloorNanos = 80_000_000L;
    /**
     * A slow line's window while its calm jitter is unknown: {@link #unknownWindowNanos} plus this per unit of floor
     * above {@link #highFloorNanos}, at most {@link #maxCalmAllowanceNanos}. Continuous at 80 ms, so a constant delay
     * just over it gains nothing (review 2026-12-20: there was no fresh view at all, every hold of a client fighting
     * from the start on a floor over 80 ms passed). Legit Clumsy lag 75 with 3 % drop (floor 163 ms) holds up to 871 ms
     * in its first fights (window 905 ms); twice the floor refused 19 of its hits, five times one.
     */
    static final double highFloorUnknownWindowPerFloor = 8.5D;
    /**
     * Least window on a slow line, per unit of floor. Smallest that keeps every legit trace: 0.25 refuses one hit of
     * delta002 on Clumsy lag 75 (floor 160 ms, calm jitter 48 ms, held 98 ms).
     */
    static final double highFloorWindowPerFloor = 0.5D;
    /** A fresh client may still be interpolating towards targets written this long before its cutoff. */
    static final long interpolationNanos = 100_000_000L;

    /**
     * A machine that has nothing to send waits this long with its acknowledgement (Linux; Windows up to 200 ms). A client
     * that answers sends it along at once, so only one that holds its answers gains by it: off its window.
     */
    private static final long DELAYED_ACK_NANOS = 40_000_000L;
    /** But an acknowledgement is only seen every 20 ms or so, and a frame passes before the client answers. */
    private static final long SEEN_NANOS = 50_000_000L;

    private FreshWindow() {
    }

    /** How long before a packet the client's machine may have acknowledged what the client still showed as unread then. */
    static long sinceAcknowledged(long window) {
        return Math.max(Math.min(window, SEEN_NANOS), window - DELAYED_ACK_NANOS);
    }

    /**
     * How far beyond its floor round trip {@code floor} this client may answer {@code now}. {@code own}: the player's
     * own part of that ({@link com.rajozost.anticheat.core.latency.ProxyLeg}), which is what a lost segment holds for.
     */
    static long nanos(LatencyTracker latency, CalmJitter calmJitter, long now, long floor, long own) {
        boolean slowLine = own > highFloorNanos;
        long calm = calmJitter.allowanceNanos(now, floor);
        if (calm < 0 && !latency.stepped(now, floor, slowLine)) {
            // Holds grow with the round trip, and more so while the line's own jitter is unknown.
            return slowLine ? Math.min(maxCalmAllowanceNanos, unknownWindowNanos
                    + (long) ((own - highFloorNanos) * highFloorUnknownWindowPerFloor)) : unknownWindowNanos;
        }
        long window = Math.max(freshToleranceNanos, Math.min(maxCalmAllowanceNanos, calm));
        return slowLine ? Math.max(window, (long) (own * highFloorWindowPerFloor)) : window;
    }
}
