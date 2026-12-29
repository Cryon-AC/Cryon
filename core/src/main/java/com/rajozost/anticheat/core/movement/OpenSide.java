package com.rajozost.anticheat.core.movement;

/**
 * One axis of a tick of {@link OpenWay}: the ways a move wanted from a range of places with a range of motions may
 * end within a range of places, and what each leaves. At most three: free, stopped by a block, held at an edge.
 */
final class OpenSide {

    /** How near a block's face a box that it stopped ends, or one held at an edge where it began. */
    private static final double FLUSH = 1.0E-6D;
    private static final int WAYS = 3;

    final double[] posLow = new double[WAYS];
    final double[] posHigh = new double[WAYS];
    final double[] motionLow = new double[WAYS];
    final double[] motionHigh = new double[WAYS];
    /** How far the way's nearest end is from the places it must end within; its result is only set where this is 0. */
    final double[] gap = new double[WAYS];
    int count;
    /** What the tick leaves of the motion: friction, at least and at most. */
    double leavesLeast;
    double leavesMost;

    /**
     * From {@code [p0, p1]} the move {@code [w0, w1]}, ending within {@code [e0, e1]}. {@code faceLow, faceHigh}: where the
     * centre of a box that a block below or above it on this axis stopped may end (NaN: no block). {@code edge}: a sneak
     * may hold it at an edge, which keeps the motion.
     */
    void move(double p0, double p1, double w0, double w1, double e0, double e1, double faceLow, double faceHigh,
            boolean edge) {
        count = 0;
        double low = Math.max(w0, e0 - p1);
        double high = Math.min(w1, e1 - p0);
        gap[0] = Math.max(0.0D, low - high);
        add(Math.max(e0, p0 + w0), Math.min(e1, p1 + w1), low, high);
        stopped(faceLow, p0, p1, w0, e0, e1, false);
        stopped(faceHigh, p0, p1, w1, e0, e1, true);
        if (edge && count < WAYS) {
            // The middle of a box that did not move is an ulp off where it was.
            double from = Math.min(p0, p0 + w0) - FLUSH;
            double to = Math.max(p1, p1 + w1) + FLUSH;
            gap[count] = Math.max(0.0D, Math.max(e0 - to, from - e1));
            add(Math.max(e0, from), Math.min(e1, to), w0, w1);
        }
    }

    /** One of the ways ends where it must. */
    boolean reaches() {
        for (int i = 0; i < count; i++) {
            if (gap[i] == 0.0D) {
                return true;
            }
        }
        return false;
    }

    /** The move went on into a block that ended it at {@code face}. */
    private void stopped(double face, double p0, double p1, double w, double e0, double e1, boolean up) {
        if (count == WAYS || !(face >= e0 - FLUSH && face <= e1 + FLUSH)) {
            return;
        }
        gap[count] = Math.max(0.0D, up ? face - FLUSH - (p1 + w) : p0 + w - face - FLUSH);
        add(Math.max(e0, face - FLUSH), Math.min(e1, face + FLUSH), 0.0D, 0.0D);
    }

    private void add(double p0, double p1, double m0, double m1) {
        posLow[count] = p0;
        posHigh[count] = p1;
        motionLow[count] = m0 * (m0 < 0.0D ? leavesMost : leavesLeast);
        motionHigh[count++] = m1 * (m1 > 0.0D ? leavesMost : leavesLeast);
    }
}
