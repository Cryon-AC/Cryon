package com.rajozost.anticheat.core.check.killaura;

/**
 * Proves that a wall separates the attacker's eye from a target box, independent of where the attacker looked.
 *
 * <p>Vanilla {@code EntityRenderer.getMouseOver} selects an entity only if the look ray enters its box (grown by the
 * collision border) strictly before the first block the ray hits ({@code World.rayTraceBlocks}, which visits every
 * block along the ray up to the block reach). A full cube is hit where the ray enters it.
 *
 * <p>Take an axis-aligned plane at a whole block coordinate with every possible eye point on one side and the whole
 * target box on the other. Every straight line from an eye point to the box crosses the plane inside a rectangle that
 * follows from the two boxes. If every block of the layer just beyond the plane is solid across that rectangle, any
 * look ray that could reach the box enters a solid block at the plane first, at most as far as the box: no rotation
 * hits the target. One layer of solid blocks is enough; walls with gaps, corners or diagonal shapes are not proven
 * (no flag).
 */
final class WallGeometry {

    /** Largest number of blocks checked on one plane; bigger rectangles are not proven. */
    static final int MAX_LAYER_BLOCKS = 64;
    /** Grows the crossing rectangle for float error, so edge-touching lines are covered. */
    private static final double EPSILON = 1.0e-4D;
    /** No blocking plane. */
    static final long NONE = Long.MIN_VALUE;

    private WallGeometry() {
    }

    /**
     * Returns the blocking plane as {@code axis * 2 + (positive ? 1 : 0)} in the low bits and the plane coordinate in
     * the high bits ({@link #encode}), or {@link #NONE} if no single solid layer separates the boxes. Boxes are
     * {@code {minX, minY, minZ, maxX, maxY, maxZ}}; {@code ackedSequence} is passed on to {@link BlockView#solid}.
     */
    static long blockingPlane(double[] eye, double[] target, BlockView blocks, long ackedSequence) {
        for (int axis = 0; axis < 3; axis++) {
            // Eye before the plane, target after it (positive direction).
            int first = (int) Math.ceil(eye[axis + 3]);
            int last = (int) Math.floor(target[axis]);
            for (int k = first; k <= last; k++) {
                if (layerSolid(eye, target, axis, k, k, blocks, ackedSequence)) {
                    return encode(axis, true, k);
                }
            }
            // Eye after the plane, target before it (negative direction): the layer is the block below the plane.
            first = (int) Math.floor(eye[axis]);
            last = (int) Math.ceil(target[axis + 3]);
            for (int k = first; k >= last; k--) {
                if (layerSolid(eye, target, axis, k, k - 1, blocks, ackedSequence)) {
                    return encode(axis, false, k);
                }
            }
        }
        return NONE;
    }

    /** True if {@code plane}, as returned by {@link #blockingPlane} for these boxes, is still a solid layer. */
    static boolean holds(double[] eye, double[] target, long plane, BlockView blocks, long ackedSequence) {
        int code = (int) (plane & 0xFF);
        int k = (int) (plane >> 8);
        return layerSolid(eye, target, code / 2, k, (code & 1) != 0 ? k : k - 1, blocks, ackedSequence);
    }

    static long encode(int axis, boolean positive, int plane) {
        return ((long) plane << 8) | (axis * 2 + (positive ? 1 : 0));
    }

    /** Largest distance between a point of box {@code a} and a point of box {@code b}. */
    static double maxDistance(double[] a, double[] b) {
        double sum = 0.0D;
        for (int axis = 0; axis < 3; axis++) {
            double d = Math.max(a[axis + 3] - b[axis], b[axis + 3] - a[axis]);
            sum += d * d;
        }
        return Math.sqrt(sum);
    }

    static String describe(long plane) {
        int code = (int) (plane & 0xFF);
        int coordinate = (int) (plane >> 8);
        return "xyz".charAt(code / 2) + "=" + coordinate + ((code & 1) != 0 ? " (+)" : " (-)");
    }

    /** True if every block of layer {@code layer} along {@code axis} is solid where lines cross plane {@code k}. */
    private static boolean layerSolid(double[] eye, double[] target, int axis, int k, int layer, BlockView blocks,
                                      long ackedSequence) {
        // Crossing parameter t = (k - e) / (p - e) along the axis; monotonic in e and p, so its extremes are at the
        // corners of the two intervals.
        double tMin = Double.POSITIVE_INFINITY;
        double tMax = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 2; i++) {
            double e = eye[axis + 3 * i];
            for (int j = 0; j < 2; j++) {
                double p = target[axis + 3 * j];
                double t;
                if (p == e) {
                    // Both on the plane: the line lies in it; cover the whole span.
                    t = i == j ? 0.0D : 1.0D;
                } else {
                    t = (k - e) / (p - e);
                }
                t = Math.max(0.0D, Math.min(1.0D, t));
                tMin = Math.min(tMin, t);
                tMax = Math.max(tMax, t);
            }
        }
        int b = (axis + 1) % 3;
        int c = (axis + 2) % 3;
        int b0 = (int) Math.floor(crossMin(eye, target, b, tMin, tMax) - EPSILON);
        int b1 = (int) Math.floor(crossMax(eye, target, b, tMin, tMax) + EPSILON);
        int c0 = (int) Math.floor(crossMin(eye, target, c, tMin, tMax) - EPSILON);
        int c1 = (int) Math.floor(crossMax(eye, target, c, tMin, tMax) + EPSILON);
        if ((long) (b1 - b0 + 1) * (c1 - c0 + 1) > MAX_LAYER_BLOCKS) {
            return false;
        }
        int[] xyz = new int[3];
        xyz[axis] = layer;
        for (int u = b0; u <= b1; u++) {
            xyz[b] = u;
            for (int v = c0; v <= c1; v++) {
                xyz[c] = v;
                if (!blocks.solid(xyz[0], xyz[1], xyz[2], ackedSequence)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Smallest coordinate on {@code axis} of a crossing point: (1 - t) * eyeMin + t * targetMin over t. */
    private static double crossMin(double[] eye, double[] target, int axis, double tMin, double tMax) {
        return Math.min((1.0D - tMin) * eye[axis] + tMin * target[axis],
                (1.0D - tMax) * eye[axis] + tMax * target[axis]);
    }

    private static double crossMax(double[] eye, double[] target, int axis, double tMin, double tMax) {
        return Math.max((1.0D - tMin) * eye[axis + 3] + tMin * target[axis + 3],
                (1.0D - tMax) * eye[axis + 3] + tMax * target[axis + 3]);
    }
}
