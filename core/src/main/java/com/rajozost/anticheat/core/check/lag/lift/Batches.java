package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.util.Stamps;

/**
 * Whether a client's ticks and its answers to keep-alives come together. Both frames as long as a tick and a client that
 * holds its own packets and lets go of them all at once bring its ticks late and several at a time. But the network thread
 * answers a keep-alive between the frames, and only what holds everything keeps that answer until the next tick too.
 * O(1), no allocation.
 */
final class Batches {

    /** The line may bring what was written together this far apart. */
    private static final long TOGETHER_NANOS = 8_000_000L;
    /** Fewer say nothing. */
    private static final int LEAST = 20;
    /** With frames of a tick one in three is by chance as near to a tick. */
    private static final double SHARE = 0.6D;

    private long lastTick = Stamps.NEVER;
    /** A keep-alive's answer that came with no tick so far. */
    private long alone = Stamps.NEVER;
    private int answers;
    private int together;

    /** The answer to a keep-alive, in a fight. */
    void onAnswer(long nanos) {
        answers++;
        if (lastTick != Stamps.NEVER && nanos - lastTick < TOGETHER_NANOS) {
            together++;
        } else {
            alone = nanos;
        }
    }

    void onTick(long nanos) {
        if (alone != Stamps.NEVER && nanos - alone < TOGETHER_NANOS) {
            together++;
        }
        alone = Stamps.NEVER;
        lastTick = nanos;
    }

    boolean together() {
        return answers >= LEAST && together > SHARE * answers;
    }

    void clear() {
        answers = 0;
        together = 0;
        alone = Stamps.NEVER;
    }
}
