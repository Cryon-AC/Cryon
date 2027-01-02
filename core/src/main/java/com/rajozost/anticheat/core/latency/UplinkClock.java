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
 * ticks than time passed in the silence: it dates such a burst too early, by at most the silence.
 *
 * <p>Only a silence a TCP retransmission explains is dated: at most twice the round trip plus Linux's minimum
 * retransmission timeout ({@value #RTO_MIN_MS} ms), and never more than {@value #MAX_CREDIT_MS} ms. The round trip is the
 * floor, or what the kernel measures on a line that varies. A longer silence is dated twice in {@value #LONG_EVERY_SECONDS} s:
 * <ul>
 *   <li>up to three timeouts: the retransmission of a lost segment was lost as well (the second timeout is doubled). That
 *   is rare on a line one can play on and what a Blink does all the time (at a 20 ms floor: 450 ms and more);</li>
 *   <li>up to {@value #LOST_MS} ms if the kernel saw a segment wait behind a lost one meanwhile ({@link
 *   SocketAcks#lostSince}), or that the line was dead ({@link SocketAcks#silent}).</li>
 * </ul>
 *
 * <p>While the server itself stands still ({@link LatencyTracker#serverPausedNanos}), it reads nothing: that time is no
 * part of a silence. What came meanwhile it reads in up to {@value #CATCH_UP_MS} ms: the burst goes on until then.
 *
 * <p>Several segments are often lost together. The next one comes after another silence, and what waited behind it was
 * sent before the first burst arrived: silences that follow one another, with nothing on its own between them, count as one,
 * which may always take three timeouts. What was lost may also come a segment a round trip at first: the burst goes on until
 * {@value #MEND_TRIPS} of them have passed.
 *
 * <p>Single writer (the connection's network thread), O(1), no allocation.
 */
public final class UplinkClock {

    static final long TICK_MS = 50L;
    static final long BURST_GAP_MS = 10L;
    static final long SILENCE_MS = 100L;
    static final long MAX_CREDIT_MS = 1000L;
    static final long RTO_MIN_MS = 200L;
    static final long LONG_EVERY_SECONDS = 30L;
    static final long LOST_MS = 1500L;
    static final long MEND_TRIPS = 2L;
    static final long CATCH_UP_MS = 200L;
    /** So many timeouts one lost segment takes at most, and several lost together or one that was lost twice. */
    private static final int ONE_LOST = 2;
    private static final int SEVERAL_LOST = 3;
    private static final long MS = 1_000_000L;
    private static final long TICK_NANOS = TICK_MS * MS;
    private static final long BURST_GAP_NANOS = BURST_GAP_MS * MS;
    private static final long SILENCE_NANOS = SILENCE_MS * MS;
    private static final long MAX_CREDIT_NANOS = MAX_CREDIT_MS * MS;
    private static final long RTO_MIN_NANOS = RTO_MIN_MS * MS;
    private static final long LONG_EVERY_NANOS = LONG_EVERY_SECONDS * 1000L * MS;
    private static final long LOST_NANOS = LOST_MS * MS;
    private static final long CATCH_UP_NANOS = CATCH_UP_MS * MS;
    private static final long NONE = Long.MIN_VALUE / 4;

    private final LatencyTracker latency;
    private final SocketAcks socket;
    private long lastNanos = NONE;
    private boolean bursting;
    /** Dated time of the last flying packet. */
    private long tickDate = NONE;
    /** Latest answer bound in the current burst, at least the arrival of the last packet before it. */
    private long answerBound = NONE;
    /** The last packet before the silence that led to the current burst, or before the first of several. */
    private long silentSince = NONE;
    /** How long the server itself stood still since then. */
    private long paused;
    /** When the first packet after the silence came. */
    private long burstSince = NONE;
    /** Silences followed one another for longer than losses do: until a packet comes on its own, each counts alone. */
    private boolean endless;
    /** Whether a retransmission explains the silence before the current burst (class comment). */
    private boolean explained;
    /** Nothing has arrived on its own since the long silence that ended at {@link #lastLong}. */
    private boolean mending;
    /** The latest known floor of the player's own part of the round trip. */
    private long trip = MAX_CREDIT_NANOS / 2L - RTO_MIN_NANOS;
    /** One retransmission timeout, from that or the kernel's own round trip: a line that varies waits longer. */
    private long timeout = trip + RTO_MIN_NANOS;
    /** The end of the last dated silence longer than two of them, and of the one before. */
    private long lastLong = NONE;
    private long longBefore = NONE;

    public UplinkClock(LatencyTracker latency, SocketAcks socket) {
        this.latency = latency;
        this.socket = socket;
    }

    /** A flying packet that ends a client tick arrived: when it is dated. */
    public long onTick(long nanos) {
        tickDate = arrive(nanos) ? date(nanos) : nanos;
        return tickDate;
    }

    /**
     * An own transaction or a keep-alive written at {@code writeNanos} was answered at {@code nanos}; {@code floorNanos} the
     * connection's floor round trip (-1 unknown), {@code ownNanos} the player's own part of it, over which a lost
     * segment is sent again ({@link ProxyLeg}).
     */
    public void onAnswer(long nanos, long writeNanos, long floorNanos, long ownNanos) {
        if (floorNanos >= 0) {
            trip = ownNanos;
            timeout = Math.max(ownNanos, socket.recentRttNanos(nanos)) + RTO_MIN_NANOS;
        }
        if (arrive(nanos) && floorNanos >= 0) {
            answerBound = Math.max(answerBound, writeNanos + floorNanos);
        }
    }

    /** A packet sent within the client's next tick arrived at {@code nanos} (an attack): when it is dated. */
    public long onPacketInTick(long nanos) {
        return arrive(nanos) ? date(nanos) : nanos;
    }

    private long date(long nanos) {
        if (tickDate == NONE || !explained) {
            return nanos;
        }
        return Math.min(nanos, Math.max(nanos - LOST_NANOS - paused, Math.max(tickDate + TICK_NANOS, answerBound)));
    }

    /** Records an arrival; true if it belongs to a burst after an uplink silence. */
    private boolean arrive(long nanos) {
        if (lastNanos == NONE) {
            lastNanos = nanos;
            return false;
        }
        long gap = nanos - lastNanos;
        lastNanos = nanos;
        if (gap >= SILENCE_NANOS) {
            // Several segments may be lost: the next one's silence follows the burst that ended the first's.
            boolean mended = mending && nanos - lastLong <= timeouts(ONE_LOST);
            boolean next = bursting && (mended || !endless && lost(nanos, silentSince, SEVERAL_LOST));
            endless = bursting && !next;
            silentSince = next ? silentSince : nanos - gap;
            paused = latency.serverPausedNanos(silentSince, nanos);
            answerBound = next ? Math.max(answerBound, tickDate) : silentSince;
            explained = next || lost(nanos, silentSince, ONE_LOST);
            burstSince = mended ? burstSince : nanos;
            if (explained && !mended && nanos - silentSince - paused > timeouts(next ? SEVERAL_LOST : ONE_LOST)) {
                longBefore = lastLong;
                lastLong = nanos;
                mending = true;
            }
            bursting = true;
        } else if (gap > BURST_GAP_NANOS && !(explained && goesOn(nanos, gap))) {
            bursting = false;
            mending = false;
        }
        return bursting;
    }

    /**
     * Whether lost segments explain that nothing came from {@code since} to {@code nanos}, or only what was sent again:
     * always up to {@code most} timeouts.
     */
    private boolean lost(long nanos, long since, int most) {
        long silence = nanos - since - latency.serverPausedNanos(since, nanos);
        if (silence <= timeouts(most) || silence > LOST_NANOS || nanos - longBefore < LONG_EVERY_NANOS) {
            return silence <= timeouts(most);
        }
        return silence <= timeouts(SEVERAL_LOST) || socket.lostSince(since)
                || socket.silent(since, since + timeouts(ONE_LOST));
    }

    private long timeouts(int count) {
        return Math.min(MAX_CREDIT_NANOS, count * timeout);
    }

    /** The next lost segment came, a round trip after the one that ended the silence, or the server still catches up. */
    private boolean goesOn(long nanos, long gap) {
        return gap >= trip && nanos - burstSince <= MEND_TRIPS * trip
                || paused > 0L && nanos - burstSince <= CATCH_UP_NANOS;
    }
}
