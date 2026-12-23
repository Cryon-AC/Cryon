package com.rajozost.anticheat.core.movement;

/**
 * What a 1.9+ client keeps of its body between ticks, as the bits of {@link PlayerPhysics#body}: the pose its box has,
 * and how it swims.
 */
final class Body {

    static final int STANDING = 0;
    static final int CROUCHING = 1;
    static final int SWIMMING = 2;
    static final int POSE = 3;
    /** {@link PlayerPhysics#body}: {@code Entity.isSwimming}. */
    static final int SWIMS = 4;
    /**
     * {@link PlayerPhysics#body}: the eyes were in water at the start of the last tick (1.16+ swims by it a tick
     * later).
     */
    static final int EYES_WET = 8;
    /**
     * {@link PlayerPhysics#body}: 1.14 and 1.15, the last move ended in lava ({@code Entity.isInLava} is a flag there).
     */
    static final int TOUCHED_LAVA = 16;
    /** {@link PlayerPhysics#body}: the pose depended on a block not known. */
    static final int UNSURE = 32;
    /** {@link PlayerPhysics#body}: a swim may have begun in a tick that was not played ({@link PoseFit#skipped}). */
    static final int SWIM_UNSEEN = 64;
    /**
     * {@link PlayerPhysics#body}: 1.9-1.13, an ulp of the client's box against a wall decided whether it took the new
     * pose.
     */
    static final int POSE_EITHER = 128;

    private Body() {
    }

    /** The other pose or swim {@link PlayerPhysics#body} may begin a tick with, itself if there is none. */
    static int other(int body) {
        if ((body & POSE_EITHER) != 0) {
            return body ^ CROUCHING;
        }
        if ((body & SWIMS) != 0) {
            // The server's own flags (sent back to the player after a sprint or a sneak, without the swimming bit) stop
            // a swim, which only shows where the eyes are over the water.
            return body & ~SWIMS;
        }
        return (body & SWIM_UNSEEN) != 0 ? body & ~(POSE | SWIM_UNSEEN) | SWIMMING | SWIMS | EYES_WET : body;
    }

    /** Whether two ticks leave the same body: with {@link #POSE_EITHER} both poses stay open whichever explained it. */
    static boolean same(int a, int b) {
        return a == b || (a & b & POSE_EITHER) != 0 && ((a ^ b) & ~POSE) == 0;
    }

    /** Whether the pose of {@link PlayerPhysics#body} is not standing (crouching, swimming or crawling). */
    static boolean slow(int body) {
        return (body & POSE) != STANDING;
    }
}
