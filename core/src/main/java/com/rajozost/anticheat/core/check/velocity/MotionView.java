package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.version.SwimPose;

/** The blocks around a player that the checks need, provided by the platform. */
public interface MotionView {

    /**
     * Taken off the sides and the feet of the player's own box before it is asked for ({@link #clear}):
     * {@code Entity.moveEntity} collides on any overlap, so a ceiling 0.0006 in over the box stops a knockback, and so
     * does a block whose top is 0.0003 over the feet of a player falling beside it. Only the rounding of a player
     * standing against a wall or on a floor is taken off.
     */
    double INSET = 1.0E-6D;

    /**
     * True only if nothing in the box could have changed the client's movement in that tick: every block the box
     * touches was certainly passable on the client ({@code ackedSequence}, see {@code LatencyTracker.ackedSequence()})
     * with no collision box, liquid, cobweb, ladder or vine, and the layer below holds nothing taller than a full block
     * (fences, walls). Also false when the player may fly. When in doubt, false: an unclear box only costs a detection.
     */
    boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long ackedSequence);

    /**
     * True only if a 1.13+ client whose feet were at {@code x, y, z} when it attacked certainly had its standing or
     * sneaking eye, not the swimming pose's (0.4): no water where it may have been the tick before, and room to stand,
     * all of it settled on the client ({@code SwimPose}). When in doubt, false: such a hit is then judged with the
     * swimming eye too.
     */
    default boolean upright(double x, double y, double z, long ackedSequence) {
        return false;
    }

    /**
     * The lowest pose a 1.13+ client whose feet were at {@code x, y, z}, at most {@code slack} off, can have had when it
     * clicked a block ({@code SwimPose.lowest}); {@code maySwim}: it may sprint, so water counts too. When in doubt the
     * swimming one.
     */
    default int lowestPose(double x, double y, double z, boolean maySwim, double slack, long ackedSequence) {
        return upright(x, y, z, ackedSequence) ? SwimPose.OWN : SwimPose.LYING;
    }
}
