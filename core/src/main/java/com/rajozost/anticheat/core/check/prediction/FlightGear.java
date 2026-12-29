package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.PredictionWorld;

/**
 * Whether a modern client had what a glide or a throw takes: the server's gear of now, some ticks after the client's, or
 * what it had a moment before.
 */
final class FlightGear {

    /** Ticks after the server last had the player in something to glide with. */
    private static final int SETTLE = 40;

    private long gliderAt = Long.MIN_VALUE / 2;
    /** Of the tridents at hand when the client began to use its item. */
    private int drawn;

    /** In each tick, {@code tick} its number. */
    void load(ClientTick t, PredictionWorld world, long tick, int flags, int draws) {
        if (world.glider()) {
            gliderAt = tick;
        }
        t.startsGlide = (flags & TickQueue.STARTS_GLIDE) != 0 && tick - gliderAt < SETTLE;
        t.riptide = 0;
        t.otherRiptide = 0;
        if (draws != 0) {
            // Both the trident it began with and the one the server has now: it may have thrown it away since.
            int level = world.riptide();
            if ((draws & TickQueue.DRAWN_ENDS) != 0) {
                t.riptide = level;
                t.otherRiptide = drawn;
            }
            if ((draws & TickQueue.DRAWN_STARTS) != 0) {
                drawn = level;
            }
        }
    }
}
