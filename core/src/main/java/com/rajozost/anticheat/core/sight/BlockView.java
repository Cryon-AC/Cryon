package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.core.version.SwimPose;

/** The blocks WallA may count as walls, provided by the platform. */
public interface BlockView {

    /**
     * True only if the block was certainly a full cube on the attacker's client when it attacked: a type whose
     * ray-trace box is the whole block in every state, in a loaded chunk, and not changed, sent or dug since the
     * client's last answered transaction at the attack ({@code ackedSequence}, see
     * {@code LatencyTracker.ackedSequence()}) or within the last few seconds. When in doubt, false: a missing wall
     * only costs a detection, a wrong wall would flag a legitimate hit.
     */
    boolean solid(int x, int y, int z, long ackedSequence);

    /**
     * What is asked from here on is for an action whose packet was read at {@code nanos}: among the ticks that had
     * answered the same, that tells which of the client's own digs and clicks came before it.
     */
    default void readAt(long nanos) {
    }

    /**
     * The 1.8.9 ray shape ({@link RayShapes}) of a block that is not {@link #solid}, under the same rules: the client
     * certainly had this state at the attack (for a door, both halves), else {@link RayShapes#NONE}. Asked only by
     * proofs through a view whose {@link #shapes} is true (WallD).
     */
    default int rayShape(int x, int y, int z, long ackedSequence) {
        return RayShapes.NONE;
    }

    /**
     * The id of the block the client certainly had here at the attack (0: air), or -1 if it may have had another one or
     * the block is not known. For what stood around the attacker ({@link LowPose}).
     */
    default int type(int x, int y, int z, long ackedSequence) {
        return -1;
    }

    /**
     * The lowest pose the client can have attacked in ({@link SwimPose}): one that had no room to stand, or that swam, has
     * a lower eye than its packets say.
     */
    default int lowestPose(Stance s) {
        return LowPose.lowest(this, s.x, s.y, s.z, s.maySwim, s.slack, s.ackedSequence);
    }

    /** True if proofs through this view may count {@link #rayShape}s as well as full cubes (WallD). */
    default boolean shapes() {
        return false;
    }
}
