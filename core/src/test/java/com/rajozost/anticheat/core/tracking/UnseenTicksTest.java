package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * More ticks without a flying packet than are followed one by one (a 1.9+ viewer standing still:
 * {@link TrackedPlayer#coverUnseenTicks}): what they do to where the client can show a target.
 */
class UnseenTicksTest {

    private static final int TARGET = 7;
    private static final double TICK = SkippedTicks.TICK_NANOS;

    private final EntityTracker tracker = new EntityTracker();
    /** Transactions written, and answered at the last flying packet. */
    private long seq;
    private long acked;
    /** The skip clock of the last flying packet: it grows by a tick for every tick without one. */
    private double clock;

    @BeforeEach
    void spawnTarget() {
        tracker.onSpawn(TARGET, 96, 64 * 32, 0, seq++);
        idle(0);
        assertEquals(0.0D, target().maxRadius());
    }

    private TrackedPlayer target() {
        return tracker.get(TARGET);
    }

    /** {@code ticks} ticks without a flying packet, then one with; every transaction is answered somewhere in between. */
    private void idle(int ticks) {
        clock += ticks * TICK;
        double allowance = clock + SkippedTicks.SLACK_NANOS;
        tracker.skippedTicks(acked, seq, ticks, allowance, 0.0D, 0.0D);
        tracker.tick(seq, 0.0D, 0.0D);
        tracker.settleClock(clock, clock);
        acked = seq++;
    }

    private double farthest(double x) {
        TrackedPlayer t = target();
        double far = 0.0D;
        for (int b = 0; b < t.branchCount(); b++) {
            far = Math.max(far, Math.abs(t.branchX(b) - x) + t.branchRadius(b));
        }
        return far;
    }

    /**
     * Regression: the ball around the box of a resting target's ball was a new, larger ball at every packet, so its
     * radius grew by a factor of sqrt(3) a second: a block after 40 seconds in which both stood still, infinite (and from
     * then on not a number, which no reach or hitbox check can judge) after 22 minutes.
     */
    @Test
    void restingTargetStaysWhereItIsHoweverLongTheViewerStands() {
        for (int second = 0; second < 5_000; second++) {
            idle(19);
        }
        assertTrue(farthest(3.0D) < 1.0E-6D, "off by " + farthest(3.0D));
        assertTrue(target().maxRadius() < 1.0E-6D, "radius " + target().maxRadius());
    }

    /** A target that moves while the viewer stands is somewhere on its way, and exact again once it has arrived. */
    @Test
    void movedTargetIsOnItsWayAndExactOnceItArrived() {
        for (int second = 0; second < 100; second++) {
            idle(19);
        }
        tracker.onRelativeMove(TARGET, 32, 0, 0, seq++);
        idle(19);
        double from = Double.POSITIVE_INFINITY;
        double to = Double.NEGATIVE_INFINITY;
        TrackedPlayer t = target();
        for (int b = 0; b < t.branchCount(); b++) {
            from = Math.min(from, t.branchX(b) - t.branchRadius(b));
            to = Math.max(to, t.branchX(b) + t.branchRadius(b));
        }
        assertTrue(from <= 3.0D + 1.0D / 3.0D, "one step may be all it took: from " + from);
        assertTrue(to >= 4.0D - 1.0E-9D, "or all three: to " + to);
        assertTrue(from >= 3.0D - 1.0E-6D && to <= 4.0D + 1.0E-6D, from + " to " + to);
        for (int second = 0; second < 100; second++) {
            idle(19);
        }
        assertTrue(farthest(4.0D) < 1.0E-6D, "off by " + farthest(4.0D));
    }
}
