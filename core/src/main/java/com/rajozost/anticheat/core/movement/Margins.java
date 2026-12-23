package com.rajozost.anticheat.core.movement;

/** The distances and counts the engine's rules share. */
public final class Margins {

    /** Rounding: a legit tick is reproduced to about 1e-12; the client sends doubles. */
    public static final double EPSILON = 1.0E-5D;
    /** {@code EntityPlayerSP.onUpdateWalkingPlayer} sends a position only after a move of more than this. */
    public static final double OMIT_RADIUS = 0.03D;
    /** A correction landed on the sent position when it is this close. */
    static final double LANDED = 1.0E-9D;
    /** A jump's 0.42 is far beyond this: a tick this close to its jump prediction certainly jumped. */
    static final double JUMP_LANDED = 1.0E-5D;
    /** Farther than this from the client, a start not yet settled is not decided by the sine table (its error per tick
     * is about 2E-4). */
    static final double TRIG_GAP = 1.0E-3D;
    /** Tie-break for the client's on-ground: above {@link #LANDED}, far below {@link #EPSILON}. */
    static final double GROUND_TIE = 1.0E-8D;
    /** Slack beyond which the motion is taken as unknown: nothing is judged until it is learned again. */
    static final double MAX_SLACK = 0.5D;
    /**
     * Landed exact positions in a row after which the state is known exactly: the 1st fixes the position, the 2nd the
     * motion (the post-move motion follows from the move and the start's friction), the 3rd the start's on-ground
     * that the 2nd's friction came from.
     */
    static final int SETTLED = 3;
    /** Extra tolerance while not {@link #SETTLED}: only plain cheats are judged then. */
    static final double LOOSE = 0.01D;
    /**
     * Largest motion a sneaking player held at an edge can build along that axis: the input 0.1 x 0.98 x 0.3 x
     * 0.16277136 / 0.546^3 over 1 - 0.546, with room for a Speed effect.
     */
    static final double EDGE_SLACK = 0.15D;
    /**
     * The same for a 1.13+ client that swims along the bottom: neither slowed nor stopped from sprinting by the key.
     * The most is Depth Strider I: 0.98 x (0.02 + (0.13 - 0.02) / 3) x 0.782 over 1 - 0.782.
     */
    static final double SWIM_EDGE_SLACK = 0.2D;
    /** Motion a wrong Depth Strider level can leave in one water tick: friction 0.8 to 0.546, speed 0.02 to 0.13. */
    static final double STRIDER_SLACK = 0.2D;
    /** Motion slack decay per tick (the largest friction or drag that keeps a motion error alive). */
    static final double SLACK_DECAY = 0.98D;
    /**
     * {@link ClientState#motionSlack} after idle ticks on a ladder: a climb against a slide, after gravity and drag.
     */
    static final double CLIMB_SLACK = (0.2D + 0.15D + 0.08D) * 0.98D;
}
