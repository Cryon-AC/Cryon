package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;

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
public final class WallGeometry {

    /** Largest number of parts tried per target box (each try is one {@link Blocker} call). */
    static final int MAX_TRIES = 64;
    /** A part is not split below this size on its longest axis. */
    static final double MIN_PART = 0.1D;
    /** Grows the crossing rectangle for float error, so edge-touching lines are covered. */
    static final double EPSILON = 1.0e-4D;
    /** No blocking plane. */
    public static final long NONE = Long.MIN_VALUE;

    /** Finds what stops every line from the eye box to one part of the target, as a code, or {@link #NONE}. */
    public interface Blocker {
        long block(double[] eye, double[] part);
    }

    /** Target parts and, for each, the code of what stops the lines to it. */
    public static final class Proof {
        double[][] parts = new double[4][];
        long[] codes = new long[4];
        int size;

        /** The code of what stops the lines to the first part. */
        public long firstPlane() {
            return codes[0];
        }

        /** How many parts the target was split into: one plane each. */
        public int planes() {
            return size;
        }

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
     * proof, or null. {@code grid} splits at whole block coordinates where it can (walls follow the block grid). Splits
     * in {@code scratch} (one per thread or per owner that is never used by two threads at once): nothing is allocated
     * unless a proof is found, and the proof holds copies of its parts (the same numbers the splits produced).
     */
    public static Proof prove(double[] eye, double[] target, Blocker blocker, boolean grid, Scratch scratch) {
        if (firstCode(eye, target, blocker, grid, scratch) == NONE) {
            return null;
        }
        Proof proof = new Proof();
        for (int i = 0; i < scratch.size; i++) {
            proof.add(Arrays.copyOfRange(scratch.parts, i * 6, i * 6 + 6), scratch.codes[i]);
        }
        return proof;
    }

    /**
     * The code of the first part of the proof {@link #prove} would return, or {@link #NONE} without one, for callers
     * that only need what stands in the way: allocates nothing.
     */
    public static long firstCode(double[] eye, double[] target, Blocker blocker, boolean grid, Scratch scratch) {
        scratch.tries = 0;
        scratch.size = 0;
        return prove(eye, target, blocker, grid, scratch, 0) ? scratch.codes[0] : NONE;
    }

    /** Reusable split state for {@link #prove}. */
    public static final class Scratch {
        /** Per recursion depth: the low and the high half (a depth's halves stay intact while the low one recurses). */
        private double[][] halves = new double[8][];
        /** Proven parts so far, 6 numbers each, and their codes. */
        private double[] parts = new double[6 * 4];
        private long[] codes = new long[4];
        private int size;
        private int tries;

        private double[] half(int index) {
            if (index >= halves.length) {
                halves = Arrays.copyOf(halves, Math.max(index + 1, halves.length * 2));
            }
            double[] h = halves[index];
            if (h == null) {
                h = new double[6];
                halves[index] = h;
            }
            return h;
        }

        private void add(double[] part, long code) {
            if (size == codes.length) {
                parts = Arrays.copyOf(parts, parts.length * 2);
                codes = Arrays.copyOf(codes, codes.length * 2);
            }
            System.arraycopy(part, 0, parts, size * 6, 6);
            codes[size] = code;
            size++;
        }
    }

    private static boolean prove(double[] eye, double[] part, Blocker blocker, boolean grid, Scratch scratch,
                                 int depth) {
        if (scratch.tries++ >= MAX_TRIES) {
            return false;
        }
        long code = blocker.block(eye, part);
        if (code != NONE) {
            scratch.add(part, code);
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
        double[] low = scratch.half(2 * depth);
        System.arraycopy(part, 0, low, 0, 6);
        low[axis + 3] = at;
        double[] high = scratch.half(2 * depth + 1);
        System.arraycopy(part, 0, high, 0, 6);
        high[axis] = at;
        return prove(eye, low, blocker, grid, scratch, depth + 1) && prove(eye, high, blocker, grid, scratch, depth + 1);
    }

    /** Largest distance between a point of box {@code a} and a point of box {@code b}. */
    public static double maxDistance(double[] a, double[] b) {
        double sum = 0.0D;
        for (int axis = 0; axis < 3; axis++) {
            double d = Math.max(a[axis + 3] - b[axis], b[axis + 3] - a[axis]);
            sum += d * d;
        }
        return Math.sqrt(sum);
    }

    /** True if a rectangle on a plane of {@code axis} ({@link #lines}, {@link #beam}) lies inside {@code cover}. */
    public static boolean inside(double[] rect, double[] cover, int axis) {
        int b = (axis + 1) % 3;
        int c = (axis + 2) % 3;
        return rect[0] - EPSILON >= cover[b] && rect[1] + EPSILON <= cover[b + 3]
                && rect[2] - EPSILON >= cover[c] && rect[3] + EPSILON <= cover[c + 3];
    }

    /** True if some ray along {@code dir} from {@code eye} enters {@code target} within {@code reach}. */
    public static boolean reaches(double[] eye, double[] target, double[] dir, double reach, Aabb scratch) {
        // From the eye box's centre into the target grown by the eye box's half size (their Minkowski sum).
        double hx = (eye[3] - eye[0]) * 0.5D;
        double hy = (eye[4] - eye[1]) * 0.5D;
        double hz = (eye[5] - eye[2]) * 0.5D;
        scratch.set(target[0] - hx, target[1] - hy, target[2] - hz, target[3] + hx, target[4] + hy, target[5] + hz);
        return Intersections.rayEntryDistance(eye[0] + hx, eye[1] + hy, eye[2] + hz, dir[0], dir[1], dir[2], scratch)
                <= reach;
    }

    /** As {@link #beam} for every line from {@code eye} to {@code target}, between the planes {@code near} and {@code far}. */
    public static void lines(double[] eye, double[] target, int axis, double near, double far, double[] out) {
        double tMin = crossing(eye, target, axis, near, false);
        double tMax = crossing(eye, target, axis, far, true);
        for (int i = 0; i < 2; i++) {
            int b = (axis + 1 + i) % 3;
            out[2 * i] = crossMin(eye, target, b, tMin, tMax);
            out[2 * i + 1] = crossMax(eye, target, b, tMin, tMax);
        }
    }

    /**
     * Writes {@code {bMin, bMax, cMin, cMax}} of the rectangle on plane {@code k} of {@code axis} through which rays
     * along {@code dir} from {@code eye} reach {@code target}, the other axes in the order {@code axis + 1}, {@code axis + 2}. Returns
     * false if it is empty. {@code dir[axis]} must not be 0.
     */
    public static boolean beam(double[] eye, double[] target, double[] dir, int axis, double k, double[] out) {
        for (int i = 0; i < 2; i++) {
            int b = (axis + 1 + i) % 3;
            double r = dir[b] / dir[axis];
            // Eye points moved forward to the plane.
            double e1 = (k - eye[axis]) * r;
            double e2 = (k - eye[axis + 3]) * r;
            double min = eye[b] + Math.min(e1, e2);
            double max = eye[b + 3] + Math.max(e1, e2);
            // Target points moved back to the plane.
            double t1 = (target[axis] - k) * r;
            double t2 = (target[axis + 3] - k) * r;
            min = Math.max(min, target[b] - Math.max(t1, t2));
            max = Math.min(max, target[b + 3] - Math.min(t1, t2));
            if (max < min) {
                return false;
            }
            out[2 * i] = min;
            out[2 * i + 1] = max;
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
