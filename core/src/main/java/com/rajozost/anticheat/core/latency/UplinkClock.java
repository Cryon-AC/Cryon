package com.rajozost.anticheat.core.latency;

/**
 * Dates a packet that arrived in an uplink burst by the client's own clocks instead of its arrival (#132).
 *
 * <p>A TCP stall on the uplink (a lost segment and its retransmission) holds everything the client sent behind it and
 * then delivers it at once: ticks, answers and hits in the order they were sent. Dated by arrival, a hit in such a
 * burst looks as if the client aimed it a stall later than it did, with a view that had not caught up with what the
 * server wrote in the meantime: a held view (BacktrackE). This class gives the time the packet would have arrived
 * without the stall, as the latest of two lower bounds, never later than its arrival:
 * <ul>
 *   <li>the tick clock: one tick ({@value #TICK_MS} ms) per flying packet after the last one that arrived on its own
 *   (a 1.8.9 client sends one every tick);</li>
 *   <li>the answers: an answer in the burst to a transaction written at {@code w} was sent after the client received
 *   it, so whatever follows it would have arrived at {@code w} + the floor round trip at the earliest;</li>
 *   <li>the last packet before the silence: TCP delivers in order, so everything in the burst was sent after it.</li>
 * </ul>
 * A burst is what arrives within {@value #BURST_GAP_MS} ms of the packet before it, after an uplink silence of at
 * least {@value #SILENCE_MS} ms (no flying packet, answer, attack or keep-alive). A client that froze (a frame hitch)
 * also falls silent and then catches its ticks up in a burst, but it handled everything that reached it in the
 * frame before those ticks: its answers come first, and their bound gives the late time back. A client that held its
 * own view (Backtrack) gains nothing from this: its answers bound nothing, and the tick clock dates its hit to when
 * it was sent, which is what an undelayed uplink shows. What the tick clock cannot check is a client that sends fewer
 * ticks than time passed in the silence: it dates such a burst too early, by at most the silence. At most
 * {@value #MAX_CREDIT_MS} ms are taken off an arrival: a longer stall needs three retransmissions in a row, and a
 * client silent that long (a Blink) has its hits judged by arrival, as before.
 *
 * <p>Single writer (the connection's network thread), O(1), no allocation.
 */
public final class UplinkClock {

    static final long TICK_MS = 50L;
    static final long BURST_GAP_MS = 10L;
    static final long SILENCE_MS = 100L;
    static final long MAX_CREDIT_MS = 1000L;
    private static final long MS = 1_000_000L;
    private static final long TICK_NANOS = TICK_MS * MS;
    private static final long BURST_GAP_NANOS = BURST_GAP_MS * MS;
    private static final long SILENCE_NANOS = SILENCE_MS * MS;
    private static final long MAX_CREDIT_NANOS = MAX_CREDIT_MS * MS;
    private static final long NONE = Long.MIN_VALUE / 4;

    private long lastNanos = NONE;
    private boolean bursting;
    /** Dated time of the last flying packet. */
    private long tickDate = NONE;
    /** Latest answer bound in the current burst, at least the arrival of the last packet before it. */
    private long answerBound = NONE;

    /** Any other uplink packet that shows the line is not silent (a keep-alive answer). */
    public void onPacket(long nanos) {
        arrive(nanos);
    }

    /** A flying packet that ends a client tick arrived. */
    public void onTick(long nanos) {
        tickDate = arrive(nanos) ? date(nanos) : nanos;
    }

    /**
     * An own transaction written at {@code writeNanos} was answered at {@code nanos}; {@code floorNanos} the
     * connection's floor round trip (-1 unknown).
     */
    public void onAnswer(long nanos, long writeNanos, long floorNanos) {
        if (arrive(nanos) && floorNanos >= 0) {
            answerBound = Math.max(answerBound, writeNanos + floorNanos);
        }
    }

    /** A packet sent within the client's next tick arrived at {@code nanos} (an attack): when it is dated. */
    public long onPacketInTick(long nanos) {
        return arrive(nanos) ? date(nanos) : nanos;
    }

    private long date(long nanos) {
        if (tickDate == NONE) {
            return nanos;
        }
        return Math.min(nanos, Math.max(nanos - MAX_CREDIT_NANOS, Math.max(tickDate + TICK_NANOS, answerBound)));
    }

    /** Records an arrival; true if it belongs to a burst after an uplink silence. */
    private boolean arrive(long nanos) {
        long gap = nanos - lastNanos;
        lastNanos = nanos;
        if (gap >= SILENCE_NANOS) {
            bursting = true;
            answerBound = nanos - gap;
        } else if (gap > BURST_GAP_NANOS) {
            bursting = false;
        }
        return bursting;
    }
}
