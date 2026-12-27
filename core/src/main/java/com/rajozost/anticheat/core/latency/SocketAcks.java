package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * Which own transactions the player's machine has received, and since when that is known: its TCP stack acknowledges a
 * segment as it arrives, whatever the game does with it ({@link ConnectionEvents#socketSample}). A line that holds packets
 * holds them before that, so an answer that comes long after the acknowledgement was held behind it: in the game, or on
 * the way back, where TCP keeps every later packet behind it too.
 *
 * <p>A tick tells the two apart ({@link #unreadNanos}): a client handles everything it has received at the start of each
 * frame, before the frame's ticks. If it ran a tick that was due ({@link TickDue}) well after its machine had the
 * transaction and answers only then, the client itself held it back. No line can do that, a lost packet or a full queue
 * delay the acknowledgement or the tick's arrival, not when the tick was due.
 *
 * <p>Knows nothing without samples (older traces, not Linux, a proxy in front): every question is then answered with
 * "not known". One per connection, on its network thread. No allocation.
 */
public final class SocketAcks {

    /** Samples remembered: a power of two, over half a second of the densest sampling. */
    private static final int REMEMBERED = 32;
    /** The longest the server's kernel waits before it acknowledges on its own (Linux). */
    private static final long DELAYED_ACK_NANOS = 40_000_000L;

    /** When the samples that proved more than the one before were read, and the last transaction each covers. */
    private final RecentTimes reads = new RecentTimes(REMEMBERED);
    private final long[] sequences = new long[REMEMBERED];
    private long received;
    private long receivedWritten = Stamps.NEVER;
    private int peer = ConnectionEvents.PEER_UNKNOWN;
    private long readNanos = Stamps.NEVER;
    private long inOrderSince = Long.MAX_VALUE;
    private long rttNanos = -1L;
    private boolean allAcknowledged;
    /** The last bound that was read. */
    private long roundTrip = -1L;
    private final TickDue ticks = new TickDue();
    private boolean legacy;

    /** See {@link ConnectionEvents#socketSample}. */
    public void onSample(LatencyTracker latency, long readNanos, int peer, long writtenNanos, long inOrderSince,
                         int rttMicros, int queuedBytes) {
        this.peer = peer;
        this.readNanos = readNanos;
        this.inOrderSince = inOrderSince;
        rttNanos = rttMicros < 0 ? -1L : rttMicros * 1_000L;
        allAcknowledged = queuedBytes == 0;
        roundTrip = rttMicros < 0 ? roundTrip : rttNanos;
        if (peer != ConnectionEvents.PEER_PLAYER || writtenNanos == Stamps.NEVER) {
            return;
        }
        long covered = latency.sequenceSentBy(writtenNanos);
        if (covered > received && covered > latency.ackedSequence()) {
            received = covered;
            receivedWritten = writtenNanos;
            sequences[reads.add(readNanos)] = covered;
        }
    }

    /**
     * The earliest time at which the player's machine is known to have received own transaction {@code sequence}, or
     * {@link Stamps#NEVER}. It had it earlier, by the acknowledgement's way back and up to one sample. O(samples since).
     */
    public long receivedNanos(long sequence) {
        long at = Stamps.NEVER;
        for (int k = 1; k <= reads.size() && sequences[reads.slot(k)] >= sequence; k++) {
            at = reads.get(k);
        }
        return at;
    }

    /** When the newest own transaction was written that the player's machine is known to have, or {@link Stamps#NEVER}. */
    public long newestReceived() {
        return receivedWritten;
    }

    /** An answer to an own transaction arrived. */
    public void onAnswer(long nanos, long roundTrip) {
        ticks.onAnswer(nanos, roundTrip);
    }

    /** A tick's flying packet arrived: see {@link TickDue#onTick}. */
    public void onTick(long nanos, boolean next, boolean legacy) {
        this.legacy = legacy;
        ticks.onTick(nanos, next, legacy);
    }

    /**
     * For own transaction {@code sequence}, just answered: how long the player's machine had had it when the last tick
     * before the answer was due. Above {@link #marginNanos} the client ran that tick without it. {@link Stamps#NEVER} if
     * not known.
     */
    public long unreadNanos(long sequence) {
        long had = seesHolds() ? receivedNanos(sequence) : Stamps.NEVER;
        return had == Stamps.NEVER ? Stamps.NEVER : ticks.dueNanos() - had;
    }

    /**
     * How far {@link #unreadNanos} may be too long, but for an overloaded computer ({@link TickDue#marginNanos}). A 1.7
     * client writes with TCP_NODELAY off (1.8.9 turns it on): its socket keeps a tick's packets until the ones before
     * them are acknowledged, a round trip and the server's delay.
     */
    public long marginNanos() {
        return ticks.marginNanos() + (legacy ? roundTrip + DELAYED_ACK_NANOS : 0L);
    }

    /** True while an answer that the client holds back would be seen. */
    public boolean seesHolds() {
        return ofPlayer() && ticks.dueNanos() != Stamps.NEVER && (!legacy || roundTrip >= 0L);
    }

    /**
     * True if the client's packets are known to have come in the order it wrote them from {@code from} to {@code to}: none
     * of them waited behind a lost one. False also when another connection of the server lost one meanwhile, or when no
     * sample was read since {@code to}.
     */
    public boolean inOrder(long from, long to) {
        return inOrderSince != Long.MAX_VALUE && inOrderSince - from <= 0L && readNanos - to >= 0L;
    }

    /** The samples are about the player's own machine. */
    public boolean ofPlayer() {
        return peer == ConnectionEvents.PEER_PLAYER;
    }

    /** When the last sample was read, nothing the server had written was left unacknowledged. */
    public boolean allAcknowledged() {
        return allAcknowledged;
    }

    /** When the last sample was read, or {@link Stamps#NEVER}. */
    public long readNanos() {
        return readNanos;
    }

    /** The last upper bound of the kernel's round trip to the other end that was read, or -1. */
    public long roundTripNanos() {
        return roundTrip;
    }

    /** The same, or -1 if the last sample had none. */
    public long rttNanos() {
        return rttNanos;
    }
}
