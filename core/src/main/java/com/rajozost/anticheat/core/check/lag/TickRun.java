package com.rajozost.anticheat.core.check.lag;

/**
 * Ticks in a row, each a tick (50 ms) after the one before but for the frame it waited on and the line: how far their
 * arrivals spread tells how long the client's frames are ({@link BacktrackStepChecks}).
 *
 * <p>O(1) per tick, no allocation. Not thread safe: only the connection's network thread.
 */
final class TickRun {

    /** Ticks whose arrivals are compared to a steady 20 a second, and the fewest that say something. */
    static final int TICKS = 10;
    static final int MIN_TICKS = 8;
    /** No run was finished by this tick. */
    static final float NONE = -1F;
    private static final int TICK_MS = 50;
    /** A shorter gap: both ticks ran in one frame, or waited in one stall. */
    private static final int SAME_FRAME_MS = 25;

    private int size;
    private double late;
    private double mean;
    private double squares;
    /** Behind a stall the ticks that waited in it arrive at once. */
    private boolean draining;
    /** A gap of two ticks from a client that skips idle ones: a long frame or a tick left out, the next one tells. */
    private double pending;

    /** A tick {@code gapMs} after the one before: the variance of the run it finished, or {@link #NONE}. */
    float tick(double gapMs, boolean skipsTicks) {
        float finished = NONE;
        if (pending > 0) {
            // Under 10 fps a frame runs the ticks that came due in it at once; after a skipped tick the next is due later.
            double skipped = pending;
            pending = 0;
            if (gapMs < SAME_FRAME_MS) {
                add(skipped);
            } else {
                finished = close();
                start();
            }
        }
        if (gapMs >= BacktrackStepChecks.SMOOTH_GAP_MS) {
            draining = true;
            return Math.max(finished, close());
        }
        if (draining) {
            if (gapMs < SAME_FRAME_MS) {
                return finished;
            }
            draining = false;
        }
        if (size == 0) {
            start();
        } else if (skipsTicks && gapMs >= 2 * TICK_MS - SAME_FRAME_MS) {
            pending = gapMs;
        } else {
            add(gapMs);
            if (size >= TICKS) {
                return Math.max(finished, close());
            }
        }
        return finished;
    }

    private void start() {
        size = 1;
        late = 0;
        mean = 0;
        squares = 0;
    }

    private void add(double gapMs) {
        late += gapMs - TICK_MS;
        size++;
        double d = late - mean;
        mean += d / size;
        squares += d * (late - mean);
    }

    private float close() {
        int ticks = size;
        size = 0;
        return ticks < MIN_TICKS ? NONE : (float) (squares / (ticks - 1));
    }
}
