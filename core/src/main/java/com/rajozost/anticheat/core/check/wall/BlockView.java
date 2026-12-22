package com.rajozost.anticheat.core.check.wall;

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
     * What follows is asked of the client's world as it was for a packet of its that arrived at {@code nanos}, with
     * {@code ackedSequence} answered. For a view that knows each tick's blocks ({@link WallChecks#drainExact}).
     */
    default void asOf(long ackedSequence, long nanos) {
    }

    /**
     * Where the client may have put its player back to by itself since its last tick, which had answered {@code since}: as
     * {@code PredictionWorld.returns}, three numbers each into {@code out}; returns how many.
     */
    default int putBack(long since, double[] out) {
        return 0;
    }

    /** The player had room to stand. */
    int UPRIGHT = 0;
    /** Not under what is above it, if it is a 1.14+ client: it may crouch without the key. */
    int CROUCHING = 1;
    /** Nor crouching, or it may have swum, or it was inside a block and had any pose. */
    int LYING = 2;

    /**
     * The lowest pose the blocks may have made a 1.13+ client take by the end of the tick before the attack, with its
     * feet at {@code x, y, z} and its box {@code scale} times a player's; {@code swims}: it may have sprinted, so swum if
     * there was water. {@code lastAcked} and {@code lastNanos} are that tick's, as in {@link #asOf}.
     */
    default int pose(double x, double y, double z, double scale, boolean swims, long ackedSequence, long lastAcked,
                     long lastNanos) {
        return LowPose.possible(this, x, y, z, ackedSequence) ? LYING : UPRIGHT;
    }

    /** True if proofs through this view may count {@link #rayShape}s as well as full cubes (WallD). */
    default boolean shapes() {
        return false;
    }
}
