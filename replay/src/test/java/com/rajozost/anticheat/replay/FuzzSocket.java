package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.util.Stamps;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * The TCP connection under a {@link PacketFuzzer} as the server's kernel knows it, reported the way the plugin's sampler
 * does ({@link ConnectionEvents#socketSample}): which transactions the client's machine acknowledged, and since when no
 * segment waited behind a lost one. Its own {@link Random}: the seed's stream is the same with and without it.
 */
final class FuzzSocket {

    private static final long MS = 1_000_000L;
    private static final long DELAYED_ACK = 40L * MS;
    private static final long LATE = 20L * MS;
    private static final long EVERY = 25L * MS;
    private static final long CALM_EVERY = 1_000L * MS;

    private final Random random;
    private final long upBase;
    private final long upJitter;
    private final long roundTrip;
    /** What the server's plugin knows of its own transactions: which answer is due when. */
    private final LatencyTracker latency = new LatencyTracker();
    /** Transactions the client's machine receives: {when, written when}. */
    private final ArrayDeque<long[]> arriving = new ArrayDeque<>();
    /** Acknowledgements on their way: {when at the server, of what was written when}. */
    private final ArrayDeque<long[]> acks = new ArrayDeque<>();
    /** Client segments that arrive while one before them is missing: when. */
    private final PriorityQueue<Long> waiting = new PriorityQueue<>();
    private long lineLast;
    private long acknowledged = Stamps.NEVER;
    private long inOrderSince = Long.MAX_VALUE;
    private long next = Stamps.NEVER;
    private long sampled;

    FuzzSocket(long seed, long upBase, long upJitter, long downBase) {
        this.random = new Random(seed * 982_451_653L + 17);
        this.upBase = upBase;
        this.upJitter = upJitter;
        this.roundTrip = upBase + upJitter + downBase + DELAYED_ACK;
    }

    void transactionSent(long t, short id, long arrives) {
        latency.onTransactionSent(id, t);
        // Two written in the same nanosecond, which no server does: the first one's acknowledgement says nothing of the second.
        if (!arriving.isEmpty() && arriving.peekLast()[1] == t) {
            arriving.peekLast()[1] = t - 1L;
        }
        arriving.add(new long[]{arrives, t});
    }

    void transactionAnswered(long t, short id) {
        latency.onTransactionAck(id, t);
    }

    /** The client wrote a segment that reaches the server at {@code arrives}, or waits there for a lost one until {@code stalled}. */
    void clientWrote(long arrives, long stalled) {
        if (arrives < stalled) {
            waiting.add(arrives);
        }
    }

    /** The samples read up to {@code t}. */
    void until(long t, ConnectionEvents out) {
        if (next == Stamps.NEVER) {
            next = t;
        }
        for (; next <= t; next += EVERY) {
            long due = latency.answerDueNanos();
            if ((due == Stamps.NEVER || next - due < LATE) && next - sampled < CALM_EVERY) {
                continue;
            }
            sampled = next;
            acknowledge(next);
            while (!waiting.isEmpty() && waiting.peek() <= next) {
                waiting.poll();
                inOrderSince = next;
            }
            if (inOrderSince == Long.MAX_VALUE) {
                inOrderSince = next;
            }
            out.socketSample(t, next, ConnectionEvents.PEER_PLAYER, acknowledged, inOrderSince,
                    (int) (roundTrip / 1_000L), -1);
        }
    }

    /** The client's machine acknowledges a packet within {@link #DELAYED_ACK} of its arrival, in the order they came. */
    private void acknowledge(long t) {
        while (!arriving.isEmpty() && arriving.peek()[0] <= t) {
            long[] packet = arriving.poll();
            lineLast = Math.max(lineLast, packet[0] + (long) (random.nextDouble() * DELAYED_ACK) + upBase
                    + (long) (random.nextDouble() * upJitter));
            acks.add(new long[]{lineLast, packet[1]});
        }
        while (!acks.isEmpty() && acks.peek()[0] <= t) {
            acknowledged = acks.poll()[1];
        }
    }
}
