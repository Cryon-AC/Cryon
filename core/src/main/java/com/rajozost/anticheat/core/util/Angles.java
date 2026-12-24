package com.rajozost.anticheat.core.util;

/** Angles in degrees. */
public final class Angles {

    private Angles() {
    }

    /** Wraps an angle difference into [-180, 180). */
    public static double wrap(double degrees) {
        return degrees - 360.0D * Math.floor(degrees / 360.0D + 0.5D);
    }

    /** The yaw of a look towards a point {@code dx} and {@code dz} blocks away, from -270 to 90. */
    public static double bearing(double dx, double dz) {
        return Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
    }
}
