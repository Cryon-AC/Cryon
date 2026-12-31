package com.rajozost.anticheat.core.movement.vehicle;

import com.rajozost.anticheat.core.self.InputKeys;

/**
 * One tick of a mount that goes where its rider looks, up and down too: a happy ghast ({@code travelFlying}, from 1.21.6
 * on) and a nautilus in water ({@code travelInWater}, from 1.21.11 on). Each key gives one exact push, so the move is known
 * from the motion the last tick left. Read in Mojang's code; proven by {@code :live-test:clientOracleTest}. No state.
 */
public final class FreePhysics {

    /** What is left of the motion after a tick: of a ghast in air, a nautilus in water. */
    public static final double GHAST_DRAG = 0.91F;
    public static final double NAUTILUS_DRAG = 0.9D;
    /** {@code getRiddenInput}: forward counts whole, back and the jump key half, all times this and the flying speed. */
    private static final double GHAST_INPUT = 3.9F;
    /** {@code HappyGhast.travel}: of its flying speed. */
    private static final double GHAST_SPEED = 5.0D / 3.0D;
    /** {@code AbstractNautilus.getRiddenSpeed} in water and out of it, of its movement speed. */
    public static final double NAUTILUS_SPEED = 0.0325F;
    public static final double NAUTILUS_LAND_SPEED = 0.02F;
    /** {@code executeRidersJump}: a full dash of a nautilus in water and out of it, of its movement speed. */
    public static final double NAUTILUS_DASH = 1.2F;
    public static final double NAUTILUS_LAND_DASH = 0.5F;
    /** {@code LocalPlayer.modifyInput}: one key sideways, and with one forward or back. */
    private static final double STRAFE = 0.98F;
    private static final double DIAGONAL = 0.70710678D;
    /** The mount looks half as far up or down as its rider ({@code getRiddenRotation}). */
    private static final float PITCH = 2.0F;
    /** {@code aiStep}: a motion below this stops, per axis; and how near it a float's rounding decides. */
    private static final double CUTOFF = 0.003D;
    private static final double CLOSE = 1.0E-6D;

    private FreePhysics() {
    }

    /**
     * The push of the keys its rider held at the end of the last tick.
     *
     * @param speed the ghast's flying speed, the nautilus' movement speed
     * @param yaw   where the mount looks, and {@code pitch}
     * @param out   x, y, z
     */
    public static void push(boolean ghast, double speed, int keys, float yaw, float pitch, double[] out) {
        int ahead = InputKeys.forward(keys);
        double side = InputKeys.strafe(keys) * (ahead == 0 ? STRAFE : DIAGONAL);
        double look = Math.toRadians(pitch * PITCH);
        double part = ahead < 0 ? -0.5D : ahead;
        double forward = Math.cos(look) * part;
        double up = -Math.sin(look) * part;
        double scale = NAUTILUS_SPEED * speed;
        if (ghast) {
            up += (keys & InputKeys.JUMP) != 0 ? 0.5D : 0.0D;
            scale = GHAST_SPEED * speed;
            double input = GHAST_INPUT * speed;
            side *= input;
            up *= input;
            forward *= input;
        }
        double length = Math.sqrt(side * side + up * up + forward * forward);
        if (length > 1.0D) {
            scale /= length; // Entity.getInputVector
        }
        double turn = Math.toRadians(yaw);
        double sin = Math.sin(turn);
        double cos = Math.cos(turn);
        out[0] = (side * cos - forward * sin) * scale;
        out[1] = up * scale;
        out[2] = (forward * cos + side * sin) * scale;
    }

    /** How far the part {@code moved} of a move is from {@code motion} and {@code push} on that axis. */
    public static double miss(double moved, double motion, double push) {
        double size = Math.abs(motion);
        double off = Math.abs(moved - push - motion);
        return size >= CUTOFF + CLOSE ? off : size < CUTOFF - CLOSE ? Math.abs(moved - push)
                : Math.min(off, Math.abs(moved - push));
    }

    /**
     * As {@link #miss} where a block may have stopped this move or the one before it: then it is shorter than that, or has
     * the push alone.
     */
    public static double stoppedMiss(double moved, double motion, double push) {
        double whole = motion + push;
        double most = Math.max(0.0D, Math.max(push, whole));
        double least = Math.min(0.0D, Math.min(push, whole));
        return Math.max(0.0D, Math.max(moved - most, least - moved));
    }
}
