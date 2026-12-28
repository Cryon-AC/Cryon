package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.util.Stamps;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * The TCP connection under a {@link NetworkSimulation}, as the server's kernel knows it: when the client's machine
 * acknowledged what the server wrote, and when a segment of the client's had to wait behind a lost one. Read the way the
 * plugin's {@code SocketSampler} reads it, and reported as {@link ConnectionEvents#socketSample}.
 *
 * <p>The client's machine acknowledges a packet with the next one it sends itself, at once when a second one has come, or
 * {@link #delayedAckMs} after it came. An acknowledgement takes the client's own line, may be lost there, and never waits
 * behind a lost packet. What the game does with a packet plays no part.
 */
public final class SimSocket {

    /** Linux waits 40 ms, Windows 40 to 200. */
    public long delayedAckMs = 40;
    /**
     * The worst line for a rule that takes an acknowledgement for the game's: each packet is acknowledged at once, and
     * nothing on the way up loses or holds that (a router that sends bare acknowledgements before what waits in it).
     */
    public boolean acksPass;
    /** {@code SocketSampler}: an answer this late is looked for, this often, give or take what two looks take. */
    public long lateMs = 20;
    public long everyMs = 20;
    public long lossEveryMs = 50;
    /** Other players' lost segments per second: the kernel has one count for the whole server. */
    public double othersLost;
    public int peer = ConnectionEvents.PEER_PLAYER;
    /**
     * Another machine ends the connection for the player's, this round trip from the server, or -1: a proxy, a gaming
     * accelerator, a mobile network. It acknowledges what the server wrote, and the kernel sees nothing of the line behind
     * it, where all of the simulated loss is.
     */
    public double relayMs = -1;

    private static final long MS = 1_000_000L;
    private static final long CALM_EVERY_MS = 1_000;
    /** The first samples of a connection, and how long from one to the next. */
    private static final int FIRST = 100;
    private static final long FIRST_EVERY_MS = 100;
    /** The sampler looks every 10 ms and a bit, so its samples keep no step with the server's ticks. */
    private static final int LOOK_MS = 12;

    private Random random;
    private final Random looks = new Random(5);
    private NetworkSimulation.Link up;
    private long offset;
    private final LatencyTracker latency = new LatencyTracker();
    /** Written by the server, received by the client's machine and not acknowledged yet, by when they were written. */
    private long received = -1;
    private int unacknowledged;
    private long ackDue = Long.MAX_VALUE;
    /** Acknowledgements on their way: {when they reach the server, up to what was written when}. */
    private final PriorityQueue<long[]> acks = new PriorityQueue<>((a, b) -> Long.compare(a[0], b[0]));
    /** Transactions written and not acknowledged: when. */
    private final ArrayDeque<Long> transactions = new ArrayDeque<>();
    private long acknowledged = -1;
    private long acknowledgedTransaction = -1;
    /** Linux' round trip and how much it varies (RFC 6298), in ms. */
    private double roundTrip = -1;
    private double varies;
    /** Client segments that reach the server while one before them is missing. */
    private final PriorityQueue<Long> waiting = new PriorityQueue<>();
    private long missingUntil = -1;
    /** When the last segment that was not lost reaches the server, and those the client only writes later: {when, that}. */
    private long lineLast = -1;
    private final ArrayDeque<long[]> later = new ArrayDeque<>();
    private long lost;
    // The sampler.
    private long seenLost = -1;
    private long inOrderSince = Long.MAX_VALUE;
    private long nextTable;
    private long nextLoss;
    private long nextCalm;
    private int samples;
    private boolean late;

    void begin(NetworkSimulation.Config cfg) {
        random = new Random(cfg.seed * 982_451_653L + 11);
        up = cfg.up;
        offset = cfg.offsetNanos;
    }

    void transactionSent(long t, short id) {
        latency.onTransactionSent(id, nanos(t));
        transactions.add(t);
        if (relayMs >= 0) {
            acks.add(new long[]{t + Math.round(relayMs), t});
        }
    }

    void transactionAnswered(long t, short id) {
        latency.onTransactionAck(id, nanos(t));
    }

    /** A packet the server wrote at {@code written} reached the client's machine. */
    void clientReceived(long t, long written, long lineOpen) {
        if (relayMs >= 0) {
            return;
        }
        received = Math.max(received, written);
        if (acksPass) {
            acks.add(new long[]{t + Math.round(up.baseMs), received});
        } else if (++unacknowledged >= 2) {
            acknowledge(t, lineOpen);
        } else {
            ackDue = t + delayedAckMs;
        }
    }

    /** The client's machine sends an acknowledgement of its own. {@code lineOpen}: when its line lets it out. */
    private void acknowledge(long t, long lineOpen) {
        unacknowledged = 0;
        ackDue = Long.MAX_VALUE;
        if (random.nextDouble() >= up.loss) {
            while (!later.isEmpty() && later.peek()[0] <= t) {
                lineLast = Math.max(lineLast, later.poll()[1]);
            }
            // A line's jitter is its queues: an acknowledgement does not overtake what was written before it.
            lineLast = Math.max(lineLast, lineOpen + Math.round(up.baseMs + random.nextDouble() * up.jitterMs));
            acks.add(new long[]{lineLast, received});
        }
    }

    /**
     * The client writes a segment at {@code t} that would reach the server at {@code arrival} if it had not to wait for
     * another; {@code gone}: it was lost and comes at {@code arrival} at last.
     */
    void clientWrote(long t, long arrival, boolean gone) {
        if (relayMs >= 0) {
            return;
        }
        if (gone) {
            missingUntil = Math.max(missingUntil, arrival);
            return;
        }
        long at = Math.max(arrival, later.isEmpty() ? lineLast : later.peekLast()[1]);
        later.add(new long[]{t, at});
        if (at < missingUntil) {
            waiting.add(at);
        }
        unacknowledged = 0;
        ackDue = Long.MAX_VALUE;
        acks.add(new long[]{at, received});
    }

    /** A client segment reached the server while one before it is missing ({@link NetworkSimulation.Link#tcp}). */
    void clientSegmentWaits() {
        lost += relayMs >= 0 ? 0 : 1;
    }

    /** One millisecond at the server. {@code lineOpen}: when the client's line lets a packet written now out. */
    void step(long t, long lineOpen, ConnectionEvents sink) {
        if (t >= ackDue) {
            acknowledge(t, lineOpen);
        }
        while (!acks.isEmpty() && acks.peek()[0] <= t) {
            acknowledged = Math.max(acknowledged, acks.poll()[1]);
        }
        while (!transactions.isEmpty() && transactions.peek() <= acknowledged) {
            acknowledgedTransaction = transactions.poll();
            measured(t - acknowledgedTransaction);
        }
        while (!waiting.isEmpty() && waiting.peek() <= t) {
            waiting.poll();
            lost++;
        }
        if (othersLost > 0 && random.nextDouble() < othersLost / 1_000.0D) {
            lost++;
        }
        sample(t, sink);
    }

    private void sample(long t, ConnectionEvents sink) {
        if (t >= nextLoss) {
            nextLoss = t + lossEveryMs;
            readLoss(t);
        }
        long due = latency.answerDueNanos();
        boolean isLate = due != Stamps.NEVER && nanos(t) - due >= lateMs * MS && nanos(t) - due < 10_000 * MS;
        if (late && !isLate) {
            late = false;
            readLoss(t);
            sink.socketSample(nanos(t), nanos(t), peer, Stamps.NEVER, since(), -1, -1);
        }
        if ((isLate || t >= nextCalm) && t >= nextTable) {
            nextTable = t + everyMs + looks.nextInt(3);
            nextCalm = t + (++samples < FIRST ? FIRST_EVERY_MS : CALM_EVERY_MS) + looks.nextInt(LOOK_MS);
            late |= isLate;
            readLoss(t);
            sink.socketSample(nanos(t), nanos(t), peer,
                    acknowledgedTransaction < 0 ? Stamps.NEVER : nanos(acknowledgedTransaction), since(),
                    rttMicros(), transactions.isEmpty() ? 0 : 60 * transactions.size());
        }
    }

    private void measured(double ms) {
        if (roundTrip < 0) {
            roundTrip = ms;
            varies = ms / 2;
        }
        varies += (Math.abs(ms - roundTrip) - varies) / 4;
        roundTrip += (ms - roundTrip) / 8;
    }

    /** What {@code KernelRto} reads from the retransmission timeout, in steps of 10 ms: an upper bound, in microseconds. */
    private int rttMicros() {
        return roundTrip < 0 ? -1
                : 10_000 * ((int) ((roundTrip + Math.max(200.0D, 4 * varies)) / 10.0D) + 1) - 200_000;
    }

    private void readLoss(long t) {
        if (lost != seenLost) {
            seenLost = lost;
            inOrderSince = t;
        }
    }

    private long since() {
        return inOrderSince == Long.MAX_VALUE ? inOrderSince : nanos(inOrderSince);
    }

    private long nanos(long t) {
        return offset + t * MS + 1;
    }
}
