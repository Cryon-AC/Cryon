package com.rajozost.anticheat.core.tracking;

/**
 * While tracking is lost: a box holding every position the client can show, so the reconstruction can resume. The client
 * only ever moves towards a target (a convex step), so it stays within the box of the branches (with their radius) and
 * every target queued when tracking was lost, grown by every target queued since.
 */
final class ViewHull {

    boolean active;
    double minX;
    double minY;
    double minZ;
    double maxX;
    double maxY;
    double maxZ;
    /** For a viewer with a queue of steps: at most this many ticks of steps are left on the client. */
    double work;

    /** Starts empty. */
    void start() {
        active = true;
        minX = minY = minZ = Double.POSITIVE_INFINITY;
        maxX = maxY = maxZ = Double.NEGATIVE_INFINITY;
        work = 0.0D;
    }

    void include(double x, double y, double z, double r) {
        minX = Math.min(minX, x - r);
        minY = Math.min(minY, y - r);
        minZ = Math.min(minZ, z - r);
        maxX = Math.max(maxX, x + r);
        maxY = Math.max(maxY, y + r);
        maxZ = Math.max(maxZ, z + r);
    }

    boolean empty() {
        return !(minX <= maxX && minY <= maxY && minZ <= maxZ);
    }

    double diagonal() {
        double dx = maxX - minX;
        double dy = maxY - minY;
        double dz = maxZ - minZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Into {@code out}: min x, y, z, max x, y, z. */
    void copyTo(double[] out) {
        out[0] = minX;
        out[1] = minY;
        out[2] = minZ;
        out[3] = maxX;
        out[4] = maxY;
        out[5] = maxZ;
    }
}
