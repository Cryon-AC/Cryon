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
     * Most block layers tried per axis between the eye and the target. A hit or a dig lands within reach (5 blocks
     * in creative, plus the target's size), so a wall further out is never needed, and the work per proof stays
     * bounded whatever position the client claims: before, a far claimed eye walked every block layer up to the
     * target, per part and axis, on the main thread (packet fuzzer, #63).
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
    /**
     * Plane kinds ({@link #encode}): a layer's near face, deep inside it, or at the near face of a shaped block's box
     * ({@link RayShapes#depth}).
     */
    static final int FACE = 0;
    static final int DEEP = 1;
    static final int SHAPED = 2;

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
        return prove(eye, target, blocker, grid, new Scratch());
    }

    /**
     * As {@link #prove(double[], double[], Blocker, boolean)}, splitting in {@code scratch} (one per thread or per
     * owner that is never used by two threads at once): nothing is allocated unless a proof is found, and the proof
     * holds copies of its parts (the same numbers the splits produced).
     */
    static Proof prove(double[] eye, double[] target, Blocker blocker, boolean grid, Scratch scratch) {
        scratch.tries = 0;
        scratch.size = 0;
        if (!prove(eye, target, blocker, grid, scratch, 0)) {
            return null;
        }
        Proof proof = new Proof();
        for (int i = 0; i < scratch.size; i++) {
            proof.add(Arrays.copyOfRange(scratch.parts, i * 6, i * 6 + 6), scratch.codes[i]);
        }
        return proof;
    }

    /** Reusable split state for {@link #prove(double[], double[], Blocker, boolean, Scratch)}. */
    static final class Scratch {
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

    /**
     * Returns the blocking plane ({@link #encode}), or {@link #NONE} if no single solid layer separates the boxes.
     * Boxes are {@code {minX, minY, minZ, maxX, maxY, maxZ}}; {@code ackedSequence} is passed on to
     * {@link BlockView#solid}.
     *
     * <p>Each layer is tried at its near face and, deep, as far inside as the target allows ({@link #DEEP_GAP} before
     * it, {@link #DEEP_IN} short of the far face): a line inside a solid block at that plane has entered a solid block
     * before it. The deep plane covers lines that pass a wall's outer corner just outside the near face and enter
     * through the side, and targets whose grown box reaches into the wall's layer.
     *
     * <p>With a view that counts shaped blocks ({@link BlockView#shapes}, WallD), a cell may also be covered by its
     * block's 1.8.9 ray shape ({@link RayShapes#covers}: entered through the box's near face on the plane's axis),
     * each layer is also tried at the near faces of the shapes in it, and every plane keeps {@link #DEEP_GAP} before
     * the target: vanilla may stop a ray a few 1E-5 after it entered a shape's box ({@code RayShapeOracleTest}).
     */
    static long blockingPlane(double[] eye, double[] target, BlockView blocks, long ackedSequence) {
        boolean shapes = blocks.shapes();
        double gap = shapes ? DEEP_GAP : 0.0D;
        for (int axis = 0; axis < 3; axis++) {
            // Eye before the layer, target after its near face (positive direction).
            long from = (long) Math.ceil(eye[axis + 3]);
            long span = Math.min((long) Math.floor(target[axis]) - from, MAX_LAYERS);
            for (long i = 0; i <= span; i++) {
                int layer = (int) (from + i);
                if (layer <= target[axis] - gap
                        && layerSolid(eye, target, axis, true, layer, layer, blocks, ackedSequence)) {
                    return encode(axis, true, FACE, 0, layer);
                }
                double deep = Math.min(layer + 1.0D - DEEP_IN, target[axis] - DEEP_GAP);
                if (deep > layer + DEEP_IN
                        && layerSolid(eye, target, axis, true, deep, layer, blocks, ackedSequence)) {
                    return encode(axis, true, DEEP, 0, layer);
                }
                if (shapes) {
                    long code = shapedPlane(eye, target, axis, true, layer, blocks, ackedSequence);
                    if (code != NONE) {
                        return code;
                    }
                }
            }
            // Eye after the layer, target before its near face (negative direction).
            from = (long) Math.floor(eye[axis]) - 1L;
            span = Math.min(from - ((long) Math.ceil(target[axis + 3]) - 1L), MAX_LAYERS);
            for (long i = 0; i <= span; i++) {
                int layer = (int) (from - i);
                if (layer + 1 >= target[axis + 3] + gap
                        && layerSolid(eye, target, axis, false, layer + 1, layer, blocks, ackedSequence)) {
                    return encode(axis, false, FACE, 0, layer);
                }
                double deep = Math.max(layer + DEEP_IN, target[axis + 3] + DEEP_GAP);
                if (deep < layer + 1.0D - DEEP_IN
                        && layerSolid(eye, target, axis, false, deep, layer, blocks, ackedSequence)) {
                    return encode(axis, false, DEEP, 0, layer);
                }
                if (shapes) {
                    long code = shapedPlane(eye, target, axis, false, layer, blocks, ackedSequence);
                    if (code != NONE) {
                        return code;
                    }
                }
            }
        }
        return NONE;
    }

    /**
     * The first plane at a shape's near face in {@code layer} ({@link #shapeDepths}) where the layer stops every line,
     * at least {@link #DEEP_GAP} before the target, or {@link #NONE}.
     */
    private static long shapedPlane(double[] eye, double[] target, int axis, boolean positive, int layer,
                                    BlockView blocks, long ackedSequence) {
        double near = positive ? layer : layer + 1.0D;
        double far = positive ? Math.min(layer + 1.0D, target[axis] - DEEP_GAP)
                : Math.max(layer, target[axis + 3] + DEEP_GAP);
        if (positive ? far <= near : far >= near) {
            return NONE;
        }
        int b = (axis + 1) % 3;
        int c = (axis + 2) % 3;
        double t0 = crossing(eye, target, axis, near, false);
        double t1 = crossing(eye, target, axis, far, true);
        long mask = shapeDepths(axis, positive, layer, crossMin(eye, target, b, t0, t1),
                crossMax(eye, target, b, t0, t1), crossMin(eye, target, c, t0, t1), crossMax(eye, target, c, t0, t1),
                blocks, ackedSequence);
        for (; mask != 0L; mask &= mask - 1L) {
            int index = Long.numberOfTrailingZeros(mask);
            double k = layer + RayShapes.depth(axis, positive, index);
            if (k == near || (positive ? k > far : k < far)) {
                continue;
            }
            if (layerSolid(eye, target, axis, positive, k, layer, blocks, ackedSequence)) {
                return encode(axis, positive, SHAPED, index, layer);
            }
        }
        return NONE;
    }

    /**
     * The near-face depths ({@link RayShapes#depthMask}) of the shapes in {@code layer} where lines cross it within
     * {@code [bMin, bMax] x [cMin, cMax]}; 0 if none or above {@link #MAX_LAYER_BLOCKS} blocks. Only picks the planes
     * worth trying: each is checked in full by {@link #cellsSolid}.
     */
    static long shapeDepths(int axis, boolean positive, int layer, double bMin, double bMax, double cMin, double cMax,
                            BlockView blocks, long ackedSequence) {
        int b0 = (int) Math.floor(bMin - EPSILON);
        int b1 = (int) Math.floor(bMax + EPSILON);
        int c0 = (int) Math.floor(cMin - EPSILON);
        int c1 = (int) Math.floor(cMax + EPSILON);
        if (((long) b1 - b0 + 1L) * ((long) c1 - c0 + 1L) > MAX_LAYER_BLOCKS) {
            return 0L;
        }
        long mask = 0L;
        for (int u = b0; u <= b1; u++) {
            for (int v = c0; v <= c1; v++) {
                int x = axis == 0 ? layer : axis == 1 ? v : u;
                int y = axis == 0 ? u : axis == 1 ? layer : v;
                int z = axis == 0 ? v : axis == 1 ? u : layer;
                if (!blocks.solid(x, y, z, ackedSequence)) {
                    mask |= RayShapes.depthMask(blocks.rayShape(x, y, z, ackedSequence), axis, positive);
                }
            }
        }
        return mask;
    }

    /** True if {@code plane}, as returned by {@link #blockingPlane} for these boxes, is still a solid layer. */
    static boolean holds(double[] eye, double[] target, long plane, BlockView blocks, long ackedSequence) {
        return layerSolid(eye, target, axis(plane), positive(plane), planeAt(target, plane), layer(plane), blocks,
                ackedSequence);
    }

    /**
     * The coordinate of {@code code}'s plane for this target: the layer's near face, deep as far in as the target
     * allows, or a shape's near face in the layer.
     */
    static double planeAt(double[] target, long code) {
        int axis = axis(code);
        boolean positive = positive(code);
        int layer = layer(code);
        switch (kind(code)) {
            case DEEP:
                return positive ? Math.min(layer + 1.0D - DEEP_IN, target[axis] - DEEP_GAP)
                        : Math.max(layer + DEEP_IN, target[axis + 3] + DEEP_GAP);
            case SHAPED:
                return layer + RayShapes.depth(axis, positive, depthIndex(code));
            default:
                return positive ? layer : layer + 1;
        }
    }

    static int axis(long code) {
        return (int) (code & 0x3);
    }

    static boolean positive(long code) {
        return (code & 0x4) != 0;
    }

    static int kind(long code) {
        return (int) ((code >> 3) & 0x3);
    }

    static int depthIndex(long code) {
        return (int) ((code >> 5) & 0x3F);
    }

    static int layer(long code) {
        return (int) (code >> 11);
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

    /**
     * Axis in bits 0-1, direction in bit 2, kind ({@link #FACE}, {@link #DEEP}, {@link #SHAPED}) in bits 3-4, the
     * {@link RayShapes#depth} index of a shaped plane in bits 5-10, the layer's block coordinate above.
     */
    static long encode(int axis, boolean positive, int kind, int depthIndex, int layer) {
        return ((long) layer << 11) | ((long) depthIndex << 5) | ((long) kind << 3) | (positive ? 0x4 : 0) | axis;
    }

    /** Grows boxes for {@link #clear}: a line that only touches one still meets it. */
    private static final double TOUCH = 1.0e-7D;
    /** Most cells {@link #clear} looks at; a longer line is not known to be clear. */
    static final int MAX_CLEAR_CELLS = 256;
    private static final double[] CUBE = {0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D};

    /**
     * True if the segment from {@code (x0, y0, z0)} to {@code (x1, y1, z1)} meets no solid block and, with a view that
     * counts shapes, no box of a ray shape. Every line a proof covers meets one (it crosses a plane inside a solid
     * block or entered a shape's box before it), so a clear line from an eye point to a target point means there is no
     * proof: the checks skip the search.
     */
    static boolean clear(double x0, double y0, double z0, double x1, double y1, double z1, BlockView blocks,
                         long ackedSequence) {
        int ax = (int) Math.floor(Math.min(x0, x1) - TOUCH);
        int ay = (int) Math.floor(Math.min(y0, y1) - TOUCH);
        int az = (int) Math.floor(Math.min(z0, z1) - TOUCH);
        int bx = (int) Math.floor(Math.max(x0, x1) + TOUCH);
        int by = (int) Math.floor(Math.max(y0, y1) + TOUCH);
        int bz = (int) Math.floor(Math.max(z0, z1) + TOUCH);
        // In long: saturated coordinates (a position beyond the int range) must not overflow into a small count.
        if (((long) bx - ax + 1L) * ((long) by - ay + 1L) * ((long) bz - az + 1L) > MAX_CLEAR_CELLS) {
            return false;
        }
        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;
        boolean shapes = blocks.shapes();
        for (int x = ax; x <= bx; x++) {
            for (int y = ay; y <= by; y++) {
                for (int z = az; z <= bz; z++) {
                    if (blocks.solid(x, y, z, ackedSequence)) {
                        if (meets(x0 - x, y0 - y, z0 - z, dx, dy, dz, CUBE, 0)) {
                            return false;
                        }
                    } else if (shapes && RayShapes.meets(blocks.rayShape(x, y, z, ackedSequence), x0 - x, y0 - y,
                            z0 - z, dx, dy, dz)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** True if the segment {@code o + t * d}, t in [0, 1], meets box {@code i} of {@code boxes} grown by TOUCH. */
    static boolean meets(double ox, double oy, double oz, double dx, double dy, double dz, double[] boxes, int i) {
        double t0 = 0.0D;
        double t1 = 1.0D;
        for (int a = 0; a < 3; a++) {
            double o = a == 0 ? ox : a == 1 ? oy : oz;
            double d = a == 0 ? dx : a == 1 ? dy : dz;
            double lo = boxes[i + a] - TOUCH;
            double hi = boxes[i + a + 3] + TOUCH;
            if (d == 0.0D) {
                if (o < lo || o > hi) {
                    return false;
                }
                continue;
            }
            double ta = (lo - o) / d;
            double tb = (hi - o) / d;
            t0 = Math.max(t0, Math.min(ta, tb));
            t1 = Math.min(t1, Math.max(ta, tb));
            if (t0 > t1) {
                return false;
            }
        }
        return true;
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
        int axis = axis(plane);
        boolean positive = positive(plane);
        int layer = layer(plane);
        // The near face of the layer, as before deep planes existed.
        String at = "xyz".charAt(axis) + "=" + (positive ? layer : layer + 1) + (positive ? " (+)" : " (-)");
        switch (kind(plane)) {
            case DEEP:
                return at + " deep";
            case SHAPED:
                return at + " at " + Math.round(RayShapes.depth(axis, positive, depthIndex(plane)) * 1.0e4D) / 1.0e4D;
            default:
                return at;
        }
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
    private static boolean layerSolid(double[] eye, double[] target, int axis, boolean positive, double k, int layer,
                                      BlockView blocks, long ackedSequence) {
        double tMin = crossing(eye, target, axis, k, false);
        double tMax = crossing(eye, target, axis, k, true);
        int b = (axis + 1) % 3;
        int c = (axis + 2) % 3;
        boolean shapes = blocks.shapes();
        return cellsSolid(axis, positive, layer, k, crossMin(eye, target, b, tMin, tMax),
                crossMax(eye, target, b, tMin, tMax), crossMin(eye, target, c, tMin, tMax),
                crossMax(eye, target, c, tMin, tMax), shapes ? slope(eye, target, axis, b, positive) : 0.0D,
                shapes ? slope(eye, target, axis, c, positive) : 0.0D, blocks, ackedSequence);
    }

    /**
     * Largest {@code |d other / d axis|} of a line from the eye box to the target box, the eye before the target in
     * the {@code positive} direction or against it: the largest spread on {@code other} over the smallest gap on
     * {@code axis}, which are independent. Infinite if the boxes overlap on {@code axis}.
     */
    static double slope(double[] eye, double[] target, int axis, int other, boolean positive) {
        double gap = positive ? target[axis] - eye[axis + 3] : eye[axis] - target[axis + 3];
        if (gap <= 0.0D) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.max(Math.abs(target[other + 3] - eye[other]), Math.abs(eye[other + 3] - target[other])) / gap;
    }

    /**
     * True if lines crossing plane {@code k} (inside layer {@code layer} along {@code axis}) within
     * {@code [bMin, bMax]} on the next axis and {@code [cMin, cMax]} on the one after, grown by {@link #EPSILON}, cross
     * it in solid blocks or, with a view that counts shapes, entered a box of their block's ray shape through its near
     * face ({@link RayShapes#covers}, the lines' slopes bounded by {@code slopeB} and {@code slopeC}); false above
     * {@link #MAX_LAYER_BLOCKS} blocks.
     */
    static boolean cellsSolid(int axis, boolean positive, int layer, double k, double bMin, double bMax, double cMin,
                              double cMax, double slopeB, double slopeC, BlockView blocks, long ackedSequence) {
        bMin -= EPSILON;
        bMax += EPSILON;
        cMin -= EPSILON;
        cMax += EPSILON;
        int b0 = (int) Math.floor(bMin);
        int b1 = (int) Math.floor(bMax);
        int c0 = (int) Math.floor(cMin);
        int c1 = (int) Math.floor(cMax);
        if (((long) b1 - b0 + 1L) * ((long) c1 - c0 + 1L) > MAX_LAYER_BLOCKS) {
            return false;
        }
        boolean shapes = blocks.shapes();
        double depth = k - layer;
        for (int u = b0; u <= b1; u++) {
            for (int v = c0; v <= c1; v++) {
                // Coordinates by axis: layer on the plane's axis, u on b, v on c.
                int x = axis == 0 ? layer : axis == 1 ? v : u;
                int y = axis == 0 ? u : axis == 1 ? layer : v;
                int z = axis == 0 ? v : axis == 1 ? u : layer;
                if (blocks.solid(x, y, z, ackedSequence)) {
                    continue;
                }
                if (!shapes || !RayShapes.covers(blocks.rayShape(x, y, z, ackedSequence), axis, positive, depth,
                        Math.max(bMin, u) - u, Math.min(bMax, u + 1.0D) - u,
                        Math.max(cMin, v) - v, Math.min(cMax, v + 1.0D) - v, slopeB, slopeC)) {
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
