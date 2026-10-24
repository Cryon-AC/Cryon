package com.rajozost.anticheat.core.check.velocity;

/** The blocks around a player that the Velocity checks need, provided by the platform. */
public interface MotionView {

    /**
     * True only if nothing in the box could have changed the client's movement in that tick: every block the box
     * touches was certainly passable on the client ({@code ackedSequence}, see {@code LatencyTracker.ackedSequence()})
     * with no collision box, liquid, cobweb, ladder or vine, and the layer below holds nothing taller than a full block
     * (fences, walls). Also false when the player may fly. When in doubt, false: an unclear box only costs a detection.
     */
    boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long ackedSequence);
}
