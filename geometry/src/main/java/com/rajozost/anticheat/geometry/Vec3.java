package com.rajozost.anticheat.geometry;

/**
 * Mutable 3D vector, reused on hot paths to avoid allocation. Not thread-safe; owned by one player context.
 */
public final class Vec3 {

    public double x;
    public double y;
    public double z;

    public Vec3() {
    }

    public Vec3(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public Vec3 set(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
        return this;
    }

    public double length() {
        return Math.sqrt(x * x + y * y + z * z);
    }

    @Override
    public String toString() {
        return String.format("(%.5f, %.5f, %.5f)", x, y, z);
    }
}
