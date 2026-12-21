package com.rajozost.anticheat.core.punish;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Setback loop guard for one connection: at most {@code maxUnanswered} setbacks go out within {@code windowNanos}
 * while the client has processed no teleport since the first of them. Then nothing more is sent until it processes
 * one: a lagging client is not flooded with teleports, and a lag storm never escalates into a setback per tick.
 *
 * <p>"Processed" is any teleport the client is done with: answered ({@code PlayerContext.teleportAnswers()}), or
 * passed without the vanilla answer, its transaction answered ({@code PlayerContext.unansweredTeleports()}). Counting
 * only answers would let a client that skips them (moving on from the setback position with another packet, which
 * the 1.8.8 server also accepts) stop all setbacks after the limit. While the client has not processed the setback,
 * the 1.8.8 server ignores its moves until one matches the teleport ({@code PlayerConnection.checkMovement}). One that
 * reads the teleport but holds back the transaction after it could match it early; PredictionA does not judge it
 * then either (a teleport is pending), so no setback would be asked for, and holding transactions back is what the
 * latency checks (PingSpoof, Blink) judge.
 *
 * <p>Threads: {@link #processed()} on the connection's network thread; everything else on the main thread. O(1), no
 * allocation after construction.
 */
public final class SetbackGovernor {

    /** What {@link #decide} allows. */
    public enum Decision {
        /** Send the setback, then call {@link #sent}. */
        SEND,
        /** Hold it back; the limit was just reached (log this once). */
        STALL,
        /** Hold it back; already stalled since the last answer. */
        STALLED
    }

    /** The largest {@code maxUnanswered} a governor keeps send times for. */
    public static final int MAX_LIMIT = 32;

    private final AtomicLong answers = new AtomicLong();
    // Main thread only.
    private final long[] sentNanos = new long[MAX_LIMIT];
    private int head;
    private int count;
    private long seenAnswers;
    private boolean stalled;
    private long stalls;
    private long held;

    /** Network thread: the client processed a teleport (any: the setback's or the server's own; see above). */
    public void processed() {
        answers.incrementAndGet();
    }

    /**
     * Main thread: may a setback go out now? {@code maxUnanswered} is clamped to 1..{@link #MAX_LIMIT}; a
     * {@code windowNanos} of 0 or less means the limit counts every setback since the last answer.
     */
    public Decision decide(long now, int maxUnanswered, long windowNanos) {
        int max = Math.max(1, Math.min(MAX_LIMIT, maxUnanswered));
        long a = answers.get();
        if (a != seenAnswers) {
            // The client processed a teleport after (or while) these were sent: it is alive, start over.
            seenAnswers = a;
            count = 0;
            stalled = false;
        }
        if (stalled) {
            held++;
            return Decision.STALLED;
        }
        if (windowNanos > 0L) {
            while (count > 0 && now - sentNanos[head] > windowNanos) {
                head = (head + 1) % MAX_LIMIT;
                count--;
            }
        }
        if (count >= max) {
            stalled = true;
            stalls++;
            held++;
            return Decision.STALL;
        }
        return Decision.SEND;
    }

    /** Main thread: the setback {@link #decide} allowed was sent (the teleport was not cancelled). */
    public void sent(long now) {
        if (count == MAX_LIMIT) {
            head = (head + 1) % MAX_LIMIT;
            count--;
        }
        sentNanos[(head + count) % MAX_LIMIT] = now;
        count++;
    }

    /** Main thread: setbacks sent since the last answer and still in the window at the last {@link #decide}. */
    public int unanswered() {
        return count;
    }

    /** Main thread: true while held back until the next answer. */
    public boolean stalled() {
        return stalled;
    }

    /** Main thread: times the limit was reached (diagnostics, {@code /ac info}). */
    public long stalls() {
        return stalls;
    }

    /** Main thread: setbacks held back in all (diagnostics). */
    public long held() {
        return held;
    }
}
