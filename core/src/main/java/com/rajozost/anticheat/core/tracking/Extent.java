package com.rajozost.anticheat.core.tracking;

/** A box around places, reused. */
final class Extent {

    double minX;
    double minY;
    double minZ;
    double maxX;
    double maxY;
    double maxZ;

    void only(double x, double y, double z) {
        minX = maxX = x;
        minY = maxY = y;
        minZ = maxZ = z;
    }

    void everywhere() {
        minX = minY = minZ = Double.NEGATIVE_INFINITY;
        maxX = maxY = maxZ = Double.POSITIVE_INFINITY;
    }

    void copyFrom(Extent o) {
        minX = o.minX;
        minY = o.minY;
        minZ = o.minZ;
        maxX = o.maxX;
        maxY = o.maxY;
        maxZ = o.maxZ;
    }

    void add(double x, double y, double z) {
        minX = Math.min(minX, x);
        minY = Math.min(minY, y);
        minZ = Math.min(minZ, z);
        maxX = Math.max(maxX, x);
        maxY = Math.max(maxY, y);
        maxZ = Math.max(maxZ, z);
    }

    void add(Extent o) {
        add(o.minX, o.minY, o.minZ);
        add(o.maxX, o.maxY, o.maxZ);
    }

    void grow(double x, double y, double z) {
        minX -= x;
        minY -= y;
        minZ -= z;
        maxX += x;
        maxY += y;
        maxZ += z;
    }

    boolean near(double x, double y, double z, double reach) {
        return x > minX - reach && x < maxX + reach && y > minY - reach && y < maxY + reach && z > minZ - reach
                && z < maxZ + reach;
    }

    /** The same box, each side to within {@code by} (two endless ones are not). */
    boolean same(Extent o, double by) {
        return Math.abs(minX - o.minX) <= by && Math.abs(minY - o.minY) <= by && Math.abs(minZ - o.minZ) <= by
                && Math.abs(maxX - o.maxX) <= by && Math.abs(maxY - o.maxY) <= by && Math.abs(maxZ - o.maxZ) <= by;
    }
}
