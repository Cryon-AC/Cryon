package com.rajozost.anticheat.core.tracking;

/**
 * While tracking is lost: a box holding every position the client can show, so the reconstruction can resume. The client
 * only ever moves towards a target (a convex step), so it stays within the box of the branches (with their radius) and
 * every target queued when tracking was lost, grown by every target queued since.
 */
final class ViewHull {

    boolean active;
    /** Min x, y, z, max x, y, z. */
    final double[] box = new double[6];
    /** For a viewer with a queue of steps: at most this many ticks of steps are left on the client. */
    double work;

    void include(double x, double y, double z, double r) {
        grow(box, x, y, z, r);
    }

    double diagonal() {
        return Math.sqrt(TrackedPlayer.squared(box[3] - box[0], box[4] - box[1], box[5] - box[2]));
    }

    static boolean isEmpty(double[] box) {
        return !(box[0] <= box[3] && box[1] <= box[4] && box[2] <= box[5]);
    }

    /** The square of how far the farthest corner is from a point. */
    double farthest(double x, double y, double z) {
        return farthest(box[0], box[1], box[2], box[3], box[4], box[5], x, y, z);
    }

    /**
     * Makes each of {@code count} branches, which are in the box, a ball that holds it, with {@code left} steps left and
     * the earliest skip clock of them all. Returns the largest radius.
     */
    double hold(double[] state, long[] key, int count, int left) {
        double r = diagonal();
        double most = r;
        double clock = earliestClock(state, count);
        for (int b = 0; b < count; b++) {
            int o = b * Generation.STRIDE;
            state[o + Generation.R] = Math.max(state[o + Generation.R], r);
            state[o + Generation.CLOCK] = clock;
            key[b] = key[b] & ~Generation.INC_MASK | left;
            most = Math.max(most, state[o + Generation.R]);
        }
        return most;
    }

    static double earliestClock(double[] state, int count) {
        double earliest = Double.POSITIVE_INFINITY;
        for (int b = 0; b < count; b++) {
            earliest = Math.min(earliest, state[b * Generation.STRIDE + Generation.CLOCK]);
        }
        return earliest;
    }

    /** The square of how far the farthest corner of a box is from a point. */
    static double farthest(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           double x, double y, double z) {
        return TrackedPlayer.squared(Math.max(Math.abs(minX - x), Math.abs(maxX - x)), Math.max(Math.abs(minY - y),
                Math.abs(maxY - y)), Math.max(Math.abs(minZ - z), Math.abs(maxZ - z)));
    }

    /** Makes {@code box} hold nothing. */
    static void empty(double[] box) {
        for (int i = 0; i < 3; i++) {
            box[i] = Double.POSITIVE_INFINITY;
            box[i + 3] = Double.NEGATIVE_INFINITY;
        }
    }

    /** Grows {@code box} to hold the ball of radius {@code r} around a point. */
    static void grow(double[] box, double x, double y, double z, double r) {
        box[0] = Math.min(box[0], x - r);
        box[1] = Math.min(box[1], y - r);
        box[2] = Math.min(box[2], z - r);
        box[3] = Math.max(box[3], x + r);
        box[4] = Math.max(box[4], y + r);
        box[5] = Math.max(box[5], z + r);
    }
}
