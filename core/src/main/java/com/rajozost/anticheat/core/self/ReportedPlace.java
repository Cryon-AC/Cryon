package com.rajozost.anticheat.core.self;

/**
 * The client's {@code lastReportedPosX/Y/Z}: the last position a tick sent. A teleport answer leaves it alone, so after
 * one an omitted position is within the radius of this, not of the teleport target.
 */
final class ReportedPlace {

    /** A tick sent one. */
    boolean known;
    double x;
    double y;
    double z;

    void set(double x, double y, double z) {
        known = true;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    double distanceSquared(double x, double y, double z) {
        double dx = x - this.x;
        double dy = y - this.y;
        double dz = z - this.z;
        return dx * dx + dy * dy + dz * dz;
    }
}
