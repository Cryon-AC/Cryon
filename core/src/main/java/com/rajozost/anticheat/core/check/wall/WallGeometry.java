package com.rajozost.anticheat.core.check.wall;

import java.util.Arrays;

/**
 * Proves that something separates the attacker's eye from a target box, independent of where the attacker looked.
 *
 * <p>Vanilla {@code EntityRenderer.getMouseOver} selects an entity only if the look ray enters its box (grown by the
 * collision border) strictly before the first block the ray hits ({@code World.rayTraceBlocks}, which visits every
 * block along the ray up to the block reach) and strictly before every other entity box it enters. A full cube is hit
 * where the ray enters it.
 *
 * <p>Take an axis-aligned plane with every possible eye point on one side and the whole target box on the other.
 * Every straight line from an eye point to the box crosses the plane inside a rectangle that follows from the two
 * boxes. If that rectangle lies inside something the ray stops at (a layer of solid blocks just beyond a whole-block
 * plane, or another player's box), any look ray that could reach the box stops there first: no rotation hits the
 * target.
 *
 * <p>One plane rarely covers a corner, a staircase or a wall of mixed heights. {@link #prove} therefore splits the
 * target box into parts until each part has a plane of its own: a ray that reaches the target enters it through some
 * part, and the line to that entry point is stopped before it. Real gaps stay unproven (no flag).
 */
final class WallGeometry {

    /**
     * Most block layers tried per axis between the eye and the target: a hit lands within reach (6 blocks at most in
     * creative), so a wall further out is never needed, and the work per attack stays bounded whatever position the
     * client claims (a far-away claimed eye looped over every layer up to the target on the main thread).
     */
    static final long MAX_LAYERS = 16;
    /** Largest number of blocks checked on one plane; bigger rectangles are not proven. */
    static final int MAX_LAYER_BLOCKS = 64;
    /** Largest number of parts tried per target box (each try is one {@link Blocker} call). */
    static final int MAX_TRIES = 64;
    /** A part is not split below this size on its longest axis. */
    static final double MIN_PART = 0.1D;
    /** Grows the crossing rectangle for float error, so edge-touching lines are covered. */
    static final double EPSILON = 1.0e-4D;
    /** A deep plane stays this far inside its layer. */
    static final double DEEP_IN = 1.0e-3D;
    /** A deep plane lies at least this far before the target along its axis. */
    static final double DEEP_GAP = 1.0e-3D;
    /** No blocking plane. */
    static final long NONE = Long.MIN_VALUE;

    /** Finds what stops every line from the eye box to one part of the target, as a code, or {@link #NONE}. */
    interface Blocker {
        long block(double[] eye, double[] part);
    }

    /** Target parts and, for each, the code of what stops the lines to it. */
    static final class Proof {
        double[][] parts = new double[4][];
        long[] codes = new long[4];
        int size;

        void add(double[] part, long code) {
            if (size == parts.length) {
                parts = Arrays.copyOf(parts, size * 2);
                codes = Arrays.copyOf(codes, size * 2);
            }
            parts[size] = part;
            codes[size] = code;
            size++;
        }
    }

    private WallGeometry() {
    }

    /**
     * Splits {@code target} until {@code blocker} stops the lines to every part, within {@link #MAX_TRIES}. Returns the
     * proof, or null. {@code grid} splits at whole block coordinates where it can (walls follow the block grid).
     */
    static Proof prove(double[] eye, double[] target, Blocker blocker, boolean grid) {
        Proof proof = new Proof();
        int[] tries = {0};
        return prove(eye, target, blocker, grid, proof, tries) ? proof : null;
    }

    private static boolean prove(double[] eye, double[] part, Blocker blocker, boolean grid, Proof proof,
                                 int[] tries) {
        if (tries[0]++ >= MAX_TRIES) {
            return false;
        }
        long code = blocker.block(eye, part);
        if (code != NONE) {
            proof.add(part, code);
            return true;
        }
        int axis = 0;
        for (int a = 1; a < 3; a++) {
            if (part[a + 3] - part[a] > part[axis + 3] - part[axis]) {
                axis = a;
            }
        }
        double min = part[axis];
        double max = part[axis + 3];
        if (max - min < 2.0D * MIN_PART) {
            return false;
        }
        double at = (min + max) * 0.5D;
        if (grid) {
            // The whole coordinate inside the part nearest its middle, if one leaves both halves big enough.
            double whole = Math.rint(at);
            if (whole - min < MIN_PART || max - whole < MIN_PART) {
                whole = whole < at ? whole + 1.0D : whole - 1.0D;
            }
            if (whole - min >= MIN_PART && max - whole >= MIN_PART) {
                at = whole;
            }
        }
        double[] low = part.clone();
        low[axis + 3] = at;
        double[] high = part.clone();
        high[axis] = at;
        return prove(eye, low, blocker, grid, proof, tries) && prove(eye, high, blocker, grid, proof, tries);
    }

    /**
     * Returns the blocking plane ({@link #encode}), or {@link #NONE} if no single solid layer separates the boxes.
     * Boxes are {@code {minX, minY, minZ, maxX, maxY, maxZ}}; {@code ackedSequence} is passed on to
     * {@link BlockView#solid}.
     *
     * <p>Each layer is tried at its near face and, deep, as far inside as the target allows ({@link #DEEP_GAP} before
     * it, {@link #DEEP_IN} short of the far face): a line inside a solid block at that plane has entered a solid block
     * before it. The deep plane covers lines that pass a wall's outer corner just outside the near face and enter
     * through the side, and targets whose grown box reaches into the wall's layer.
     */
    static long blockingPlane(double[] eye, double[] target, BlockView blocks, long ackedSequence) {
        for (int axis = 0; axis < 3; axis++) {
            // Eye before the layer, target after its near face (positive direction).
            long from = (long) Math.ceil(eye[axis + 3]);
            long span = Math.min((long) Math.floor(target[axis]) - from, MAX_LAYERS);
            for (long i = 0; i <= span; i++) {
                int layer = (int) (from + i);
                if (layer <= target[axis] && layerSolid(eye, target, axis, layer, layer, blocks, ackedSequence)) {
                    return encode(axis, true, false, layer);
                }
                double deep = Math.min(layer + 1.0D - DEEP_IN, target[axis] - DEEP_GAP);
                if (deep > layer + DEEP_IN && layerSolid(eye, target, axis, deep, layer, blocks, ackedSequence)) {
                    return encode(axis, true, true, layer);
                }
            }
            // Eye after the layer, target before its near face (negative direction).
            from = (long) Math.floor(eye[axis]) - 1L;
            span = Math.min(from - ((long) Math.ceil(target[axis + 3]) - 1L), MAX_LAYERS);
            for (long i = 0; i <= span; i++) {
                int layer = (int) (from - i);
                if (layer + 1 >= target[axis + 3]
                        && layerSolid(eye, target, axis, layer + 1, layer, blocks, ackedSequence)) {
                    return encode(axis, false, false, layer);
                }
                double deep = Math.max(layer + DEEP_IN, target[axis + 3] + DEEP_GAP);
                if (deep < layer + 1.0D - DEEP_IN
                        && layerSolid(eye, target, axis, deep, layer, blocks, ackedSequence)) {
                    return encode(axis, false, true, layer);
                }
            }
        }
        return NONE;
    }

    /** True if {@code plane}, as returned by {@link #blockingPlane} for these boxes, is still a solid layer. */
    static boolean holds(double[] eye, double[] target, long plane, BlockView blocks, long ackedSequence) {
        int axis = (int) (plane & 0x3);
        boolean positive = (plane & 0x4) != 0;
        boolean deep = (plane & 0x8) != 0;
        int layer = (int) (plane >> 4);
        double k;
        if (!deep) {
            k = positive ? layer : layer + 1;
        } else {
            k = positive ? Math.min(layer + 1.0D - DEEP_IN, target[axis] - DEEP_GAP)
                    : Math.max(layer + DEEP_IN, target[axis + 3] + DEEP_GAP);
        }
        return layerSolid(eye, target, axis, k, layer, blocks, ackedSequence);
    }

    /** True if every part of a block proof still has its solid layer. */
    static boolean holds(double[] eye, Proof proof, BlockView blocks, long ackedSequence) {
        for (int i = 0; i < proof.size; i++) {
            if (!holds(eye, proof.parts[i], proof.codes[i], blocks, ackedSequence)) {
                return false;
            }
        }
        return true;
    }

    /** Axis in bits 0-1, direction in bit 2, deep plane in bit 3, the layer's block coordinate above. */
    static long encode(int axis, boolean positive, boolean deep, int layer) {
        return ((long) layer << 4) | (deep ? 0x8 : 0) | (positive ? 0x4 : 0) | axis;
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
        int axis = (int) (plane & 0x3);
        boolean positive = (plane & 0x4) != 0;
        int layer = (int) (plane >> 4);
        // The near face of the layer, as before deep planes existed.
        return "xyz".charAt(axis) + "=" + (positive ? layer : layer + 1) + (positive ? " (+)" : " (-)")
                + ((plane & 0x8) != 0 ? " deep" : "");
    }

    /**
     * True if every line from {@code eye} to {@code target} crosses plane {@code k} on {@code axis} inside
     * {@code cover} on the other two axes. The caller makes sure the plane lies between the boxes.
     */
    static boolean crossesInside(double[] eye, double[] target, int axis, double k, double[] cover) {
        double tMin = crossing(eye, target, axis, k, false);
        double tMax = crossing(eye, target, axis, k, true);
        int b = (axis + 1) % 3;
        int c = (axis + 2) % 3;
        return crossMin(eye, target, b, tMin, tMax) - EPSILON >= cover[b]
                && crossMax(eye, target, b, tMin, tMax) + EPSILON <= cover[b + 3]
                && crossMin(eye, target, c, tMin, tMax) - EPSILON >= cover[c]
                && crossMax(eye, target, c, tMin, tMax) + EPSILON <= cover[c + 3];
    }

    /** True if every block of layer {@code layer} along {@code axis} is solid where lines cross plane {@code k}. */
    private static boolean layerSolid(double[] eye, double[] target, int axis, double k, int layer, BlockView blocks,
                                      long ackedSequence) {
        double tMin = crossing(eye, target, axis, k, false);
        double tMax = crossing(eye, target, axis, k, true);
        int b = (axis + 1) % 3;
        int c = (axis + 2) % 3;
        int b0 = (int) Math.floor(crossMin(eye, target, b, tMin, tMax) - EPSILON);
        int b1 = (int) Math.floor(crossMax(eye, target, b, tMin, tMax) + EPSILON);
        int c0 = (int) Math.floor(crossMin(eye, target, c, tMin, tMax) - EPSILON);
        int c1 = (int) Math.floor(crossMax(eye, target, c, tMin, tMax) + EPSILON);
        return cellsSolid(axis, layer, b0, b1, c0, c1, blocks, ackedSequence);
    }

    /**
     * True if every block of layer {@code layer} along {@code axis} from {@code b0} to {@code b1} on the next axis and
     * {@code c0} to {@code c1} on the one after is solid; false above {@link #MAX_LAYER_BLOCKS} blocks.
     */
    static boolean cellsSolid(int axis, int layer, int b0, int b1, int c0, int c1, BlockView blocks,
                              long ackedSequence) {
        // In long: saturated coordinates (a huge claimed position) must not overflow into a small count.
        if (((long) b1 - b0 + 1L) * ((long) c1 - c0 + 1L) > MAX_LAYER_BLOCKS) {
            return false;
        }
        int x = 0;
        int y = 0;
        int z = 0;
        for (int u = b0; u <= b1; u++) {
            for (int v = c0; v <= c1; v++) {
                // Coordinates by axis: layer on the plane's axis, u on b, v on c.
                switch (axis) {
                    case 0:
                        x = layer;
                        y = u;
                        z = v;
                        break;
                    case 1:
                        x = v;
                        y = layer;
                        z = u;
                        break;
                    default:
                        x = u;
                        y = v;
                        z = layer;
                        break;
                }
                if (!blocks.solid(x, y, z, ackedSequence)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Smallest ({@code max} false) or largest crossing parameter t = (k - e) / (p - e) along {@code axis} over every
     * eye point e and target point p. Monotonic in e and p, so the extremes are at the corners of the two intervals.
     */
    private static double crossing(double[] eye, double[] target, int axis, double k, boolean max) {
        double best = max ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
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
                best = max ? Math.max(best, t) : Math.min(best, t);
            }
        }
        return best;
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
