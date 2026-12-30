package com.rajozost.anticheat.core.movement;

/**
 * What a 1.9+ client keeps of its body between ticks, as the bits of {@link PlayerPhysics#body}: the pose its box has,
 * and how it swims.
 */
public final class Body {

    public static final int STANDING = 0;
    public static final int CROUCHING = 1;
    public static final int SWIMMING = 2;
    /** As low as {@link #SWIMMING}, but not slow: gliding, or with {@link #SPUN} thrown by a Riptide trident. */
    public static final int LYING = 3;
    public static final int POSE = 3;
    /** {@link PlayerPhysics#body}: {@code Entity.isSwimming}. */
    public static final int SWIMS = 4;
    /**
     * {@link PlayerPhysics#body}: the eyes were in water at the start of the last tick (1.16+ swims by it a tick
     * later).
     */
    public static final int EYES_WET = 8;
    /**
     * {@link PlayerPhysics#body}: 1.14 and 1.15, the last move ended in lava ({@code Entity.isInLava} is a flag there).
     */
    public static final int TOUCHED_LAVA = 16;
    /** {@link PlayerPhysics#body}: the pose depended on a block not known. */
    public static final int UNSURE = 32;
    /**
     * {@link PlayerPhysics#body}: a swim may have begun in a tick that was not played ({@link PoseFit#skipped}) or with
     * a shift key not known ({@link MovementPredictor}); with {@link #SWIMS}: or not. Until a tick shows which.
     */
    public static final int SWIM_UNSEEN = 64;
    /**
     * {@link PlayerPhysics#body}: 1.9-1.13, an ulp of the client's box against a wall decided whether it took the new
     * pose.
     */
    public static final int POSE_EITHER = 128;
    /** {@link PlayerPhysics#body}: 1.17+, the last move touched powder snow. */
    public static final int IN_SNOW = 256;
    /** {@link PlayerPhysics#body}: the move before that did, so 1.21.5+ in leather boots could climb in the last one. */
    public static final int WAS_IN_SNOW = 512;
    /** {@link PlayerPhysics#body} of a start: with the other sprint than the last tick's ({@link WordStarts}). */
    static final int OTHER_SPRINT = 1024;
    /** {@link PlayerPhysics#body}: {@code LivingEntity.isFallFlying}. */
    public static final int GLIDES = 2048;
    /** {@link PlayerPhysics#body}: {@code LivingEntity.isAutoSpinAttack}, which only the server says. */
    public static final int SPINS = 4096;
    /** {@link PlayerPhysics#body}: {@link #LYING} for a spin, not for a glide. */
    public static final int SPUN = 8192;

    private Body() {
    }

    /** The other pose or swim {@link PlayerPhysics#body} may begin a tick with, itself if there is none. */
    static int other(int body) {
        if ((body & POSE_EITHER) != 0) {
            return body ^ CROUCHING;
        }
        if ((body & (SWIMS | SWIM_UNSEEN)) == (SWIMS | SWIM_UNSEEN)) {
            return dry(body & ~(POSE | SWIMS));
        }
        if ((body & SWIMS) != 0) {
            // The server's own flags (sent back to the player after a sprint or a sneak, without the swimming bit) stop
            // a swim, which only shows where the eyes are over the water.
            return body & ~SWIMS;
        }
        return (body & SWIM_UNSEEN) != 0 ? body & ~POSE | SWIMMING | SWIMS | EYES_WET : body;
    }

    /**
     * {@code body} without a swim, if whether it swims is open: nor does one begin, for which its eyes would have to be
     * in the water. The {@link #other} does.
     */
    public static int dry(int body) {
        return (body & (SWIMS | SWIM_UNSEEN)) == SWIM_UNSEEN ? body & ~EYES_WET : body;
    }

    /**
     * Whether two ticks leave the same body: with {@link #POSE_EITHER} both poses stay open whichever explained it, with
     * {@link #SWIM_UNSEEN} both the swim and none.
     */
    static boolean same(int a, int b) {
        a &= ~WAS_IN_SNOW;
        b &= ~WAS_IN_SNOW;
        return a == b || (a & b & POSE_EITHER) != 0 && ((a ^ b) & ~POSE) == 0
                || (a & b & SWIM_UNSEEN) != 0 && ((a ^ b) & ~(POSE | SWIMS | EYES_WET)) == 0;
    }

    /** Whether the pose of {@link PlayerPhysics#body} is not standing (crouching, swimming or crawling). */
    static boolean slow(int body) {
        return (body & POSE) != STANDING;
    }
}
