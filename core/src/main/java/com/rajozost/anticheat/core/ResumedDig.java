package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * A dig the client may take up again without a new {@code C07 START} ({@code PlayerControllerMP}, 1.7.10-1.21).
 * {@code resetBlockRemoving} sends ABORT when the crosshair leaves the block with the button held (a player walks
 * through it, the mouse slips into the air) and clears {@code isHittingBlock} and the damage, but not
 * {@code currentBlock}. Back on that block {@code onPlayerDamageBlock} only asks {@code isHittingPosition}
 * ({@code currentBlock} and the same item in hand), so the damage starts over, the arm swings every tick, and one FINISH
 * follows, with no START. A START or that FINISH ends it; no second ABORT comes.
 */
final class ResumedDig {

    /** {@code getBlockReachDistance} in survival, and the block box, grown for a move the client did not send. */
    private static final double REACH = 4.6D;
    private static final double SLACK = 0.1D;

    private boolean possible;
    private boolean known;
    /** The next {@link #target} names the block of a START. */
    private boolean startPending;
    private final Aabb box = new Aabb();
    private final Vec3 look = new Vec3();

    void reset() {
        possible = false;
        known = false;
        startPending = false;
    }

    void start() {
        reset();
        startPending = true;
    }

    /** An ABORT of a dig that was started. */
    void abort() {
        possible = true;
        startPending = false;
    }

    void target(int x, int y, int z) {
        if (startPending) {
            startPending = false;
            known = true;
            box.set(x - SLACK, y - SLACK, z - SLACK, x + 1.0D + SLACK, y + 1.0D + SLACK, z + 1.0D + SLACK);
        }
    }

    /** The last START's dig was aborted and may go on: a FINISH without a START is vanilla. */
    boolean possible() {
        return possible;
    }

    /**
     * Whether the tick's mouse-over (its look from the position before its move) may hold the aborted block: a swing
     * with no START and no attack is then the held button's, as a fresh click on a block sends START.
     */
    boolean aimedAt(SelfState self, int protocol, float yaw, float pitch) {
        if (!possible || !known || !self.hasPosition()) {
            return false;
        }
        LookVector.vanilla(yaw, pitch, look);
        return hit(self, SelfState.EYE_HEIGHT)
                || (self.sneaking() || self.eyeHeightUncertain()) && hit(self, Protocols.sneakEyeHeight(protocol));
    }

    private boolean hit(SelfState self, double eye) {
        return Intersections.rayEntryDistance(self.x(), self.y() + eye, self.z(), look.x, look.y, look.z, box) <= REACH;
    }
}
