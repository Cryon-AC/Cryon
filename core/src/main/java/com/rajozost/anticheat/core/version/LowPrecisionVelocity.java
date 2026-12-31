package com.rajozost.anticheat.core.version;

/**
 * The knockback a 1.21.9+ client takes from an entity-velocity packet. Its {@code ClientboundSetEntityMotionPacket} is an
 * {@code LpVec3}: each component as 15 bits of a scale shared by the vector (its largest component rounded up to a whole
 * block per tick), so ViaVersion rounds the 1.8 server's {@code short / 8000} to steps of {@code scale / 16383} (about
 * 6E-5 for a normal knockback: 0.385 arrives as 0.38497). Older clients take the short itself. An explosion's push stays
 * exact until 26.4, which gets it as such a vector as well ({@link Translation}). From 26.1 the hit point of a right
 * click on an entity is one too.
 */
public final class LowPrecisionVelocity {

    private static final double STEPS = 32766.0D;
    /** A vector with every component below this is sent as zero ({@code LpVec3.ABS_MIN_VALUE}). */
    private static final double MIN = 1.0D / STEPS;

    private LowPrecisionVelocity() {
    }

    /** The scale the vector is packed with: 0 if it is sent as zero. */
    public static double scale(double x, double y, double z) {
        double most = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
        return most < MIN ? 0.0D : Math.ceil(most);
    }

    /** The farthest a vector that arrived as this one can be from the one that was sent: half a step on every axis. */
    static double rounding(double x, double y, double z) {
        double most = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
        // One just over a whole number, of the next scale, may arrive as that number or just under it.
        double scale = Math.floor(most + (most + 2.0D) / STEPS) + 1.0D;
        return Math.sqrt(3.0D) * scale / STEPS;
    }

    /** One component as the client reads it, with the vector's {@link #scale}. */
    public static double component(double value, double scale) {
        if (scale == 0.0D) {
            return 0.0D;
        }
        long packed = Math.round((value / scale * 0.5D + 0.5D) * STEPS);
        return (packed * 2.0D / STEPS - 1.0D) * scale;
    }
}
