package com.rajozost.anticheat.core.movement;

/** The places a player may be at, for {@link OpenWay}: from the lowest to the highest on each axis. */
final class OpenRange {

    double x0;
    double x1;
    double y0;
    double y1;
    double z0;
    double z1;

    /** Everywhere within {@code r} of a place, on each axis. */
    void around(double x, double y, double z, double r) {
        x0 = x - r;
        x1 = x + r;
        y0 = y - r;
        y1 = y + r;
        z0 = z - r;
        z1 = z + r;
    }
}
