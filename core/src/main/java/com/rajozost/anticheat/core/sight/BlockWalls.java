package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.core.util.Cells;

/**
 * What blocks stop between an eye box and a target part: the {@link WallGeometry.Blocker} for full blocks and, with a
 * view that counts them ({@link BlockView#shapes}, WallD), ray shapes. Either for every line of sight (WallA, no look
 * direction), or only for the rays along one look direction (WallC), which can prove a target that peeks over a wall.
 *
 * <p>The rays along a look start anywhere in the eye box (which the caller grows for the look direction's own error)
 * and all run along the same direction {@code d}. One that enters the part crossed the plane before it at a point that
 * is both an eye point moved along {@code d} to the plane and a part point moved back along {@code d} to it
 * ({@link WallGeometry#beam}). If that rectangle lies in solid blocks of a layer, the ray hit a block before the part;
 * if it is empty, no ray in that direction reaches the part at all.
 *
 * <p>Reused: {@link #set} before each proof. One per check, for one thread.
 */
public final class BlockWalls implements WallGeometry.Blocker {

    /**
     * Most block layers tried per axis between the eye and the target. A hit or a dig lands within reach (5 blocks
     * in creative, plus the target's size), so a wall further out is never needed, and the work per proof stays
     * bounded whatever position the client claims: before, a far claimed eye walked every block layer up to the
     * target, per part and axis, on the main thread (packet fuzzer, #63).
     */
    static final long MAX_LAYERS = 16;
    /** Largest number of blocks checked on one plane; bigger rectangles are not proven. */
    static final int MAX_LAYER_BLOCKS = 64;
    /** A deep plane stays this far inside its layer. */
    static final double DEEP_IN = 1.0e-3D;
    /** A deep plane lies at least this far before the target along its axis. */
    static final double DEEP_GAP = 1.0e-3D;
    /**
     * Plane kinds ({@link #encode}): a layer's near face, deep inside it, or at the near face of a shaped block's box
     * ({@link RayShapes#depth}).
     */
    static final int FACE = 0;
    static final int DEEP = 1;
    static final int SHAPED = 2;

    /** The look direction, or null for every line of sight. */
    private double[] dir;
    private BlockView blocks;
    private long ackedSequence;
    /** Scratch: where the lines cross a plane, {@code bMin, bMax, cMin, cMax}. */
    private final double[] rect = new double[4];
    private final double[] farRect = new double[4];

    public BlockWalls() {
    }

    public BlockWalls(double[] dir, BlockView blocks, long ackedSequence) {
        set(dir, blocks, ackedSequence);
    }

    /** {@code ackedSequence} is passed on to {@link BlockView#solid}. */
    public BlockWalls set(double[] dir, BlockView blocks, long ackedSequence) {
        this.dir = dir;
        this.blocks = blocks;
        this.ackedSequence = ackedSequence;
        return this;
    }

    /**
     * The blocking plane ({@link #encode}), or {@link WallGeometry#NONE} if no single solid layer stops every line.
     * Boxes are {@code {minX, minY, minZ, maxX, maxY, maxZ}}.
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
    @Override
    public long block(double[] eye, double[] target) {
        for (int axis = 0; axis < 3; axis++) {
            for (int side = 0; side < 2; side++) {
                boolean positive = side == 0;
                if (dir != null && !(positive ? dir[axis] > 0.0D : dir[axis] < 0.0D)) {
                    continue;
                }
                // The first layer beyond the eye, and how many there are up to the target's near face.
                long from = positive ? (long) Math.ceil(eye[axis + 3]) : (long) Math.floor(eye[axis]) - 1L;
                long span = Math.min(MAX_LAYERS, positive ? (long) Math.floor(target[axis]) - from
                        : from - ((long) Math.ceil(target[axis + 3]) - 1L));
                for (long i = 0; i <= span; i++) {
                    long code = layer(eye, target, axis, positive, (int) (positive ? from + i : from - i));
                    if (code != WallGeometry.NONE) {
                        return code;
                    }
                }
            }
        }
        return WallGeometry.NONE;
    }

    /** The first plane of {@code layer} that stops every line, or {@link WallGeometry#NONE}. */
    private long layer(double[] eye, double[] target, int axis, boolean positive, int layer) {
        boolean shapes = blocks.shapes();
        double gap = shapes ? DEEP_GAP : 0.0D;
        long face = encode(axis, positive, FACE, 0, layer);
        if ((positive ? layer <= target[axis] - gap : layer + 1 >= target[axis + 3] + gap)
                && holds(eye, target, face)) {
            return face;
        }
        long deep = encode(axis, positive, DEEP, 0, layer);
        double inside = planeAt(target, deep);
        if ((positive ? inside > layer + DEEP_IN : inside < layer + 1.0D - DEEP_IN) && holds(eye, target, deep)) {
            return deep;
        }
        if (!shapes) {
            return WallGeometry.NONE;
        }
        // The near faces of the shapes where lines cross the layer, at least DEEP_GAP before the target.
        double near = positive ? layer : layer + 1.0D;
        double far = positive ? Math.min(layer + 1.0D, target[axis] - DEEP_GAP)
                : Math.max(layer, target[axis + 3] + DEEP_GAP);
        if ((positive ? far <= near : far >= near) || !crossed(eye, target, axis, near, far)) {
            return WallGeometry.NONE;
        }
        for (long mask = shapeDepths(axis, positive, layer, rect[0], rect[1], rect[2], rect[3]); mask != 0L;
                mask &= mask - 1L) {
            int index = Long.numberOfTrailingZeros(mask);
            double k = layer + RayShapes.depth(axis, positive, index);
            if (k == near || (positive ? k > far : k < far)) {
                continue;
            }
            long code = encode(axis, positive, SHAPED, index, layer);
            if (holds(eye, target, code)) {
                return code;
            }
        }
        return WallGeometry.NONE;
    }

    /** {@link #rect}: where the lines cross {@code axis} from plane {@code near} to {@code far}; false if none does. */
    private boolean crossed(double[] eye, double[] target, int axis, double near, double far) {
        if (dir == null) {
            WallGeometry.lines(eye, target, axis, near, far, rect);
            return true;
        }
        boolean atNear = WallGeometry.beam(eye, target, dir, axis, near, rect);
        if (near == far) {
            return atNear;
        }
        if (!WallGeometry.beam(eye, target, dir, axis, far, farRect)) {
            return atNear;
        }
        for (int i = 0; i < 4; i++) {
            rect[i] = !atNear ? farRect[i] : (i & 1) == 0 ? Math.min(rect[i], farRect[i])
                    : Math.max(rect[i], farRect[i]);
        }
        return true;
    }

    /** True if {@code code}'s plane, as {@link #block} returned it for these boxes, still stops every line. */
    boolean holds(double[] eye, double[] target, long code) {
        int axis = axis(code);
        boolean positive = positive(code);
        double k = planeAt(target, code);
        if (!crossed(eye, target, axis, k, k)) {
            return true;
        }
        return cellsSolid(axis, positive, layer(code), k, rect[0], rect[1], rect[2], rect[3],
                slope(eye, target, axis, (axis + 1) % 3, positive), slope(eye, target, axis, (axis + 2) % 3, positive));
    }

    /** True if every part of a proof is still stopped. */
    public boolean holds(double[] eye, WallGeometry.Proof proof) {
        for (int i = 0; i < proof.size; i++) {
            if (!holds(eye, proof.parts[i], proof.codes[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * The near-face depths ({@link RayShapes#depthMask}) of the shapes in {@code layer} where lines cross it within
     * {@code [bMin, bMax] x [cMin, cMax]}; 0 if none or above {@link #MAX_LAYER_BLOCKS} blocks. Only picks the planes
     * worth trying: each is checked in full by {@link #cellsSolid}.
     */
    private long shapeDepths(int axis, boolean positive, int layer, double bMin, double bMax, double cMin, double cMax) {
        int b0 = (int) Math.floor(bMin - WallGeometry.EPSILON);
        int b1 = (int) Math.floor(bMax + WallGeometry.EPSILON);
        int c0 = (int) Math.floor(cMin - WallGeometry.EPSILON);
        int c1 = (int) Math.floor(cMax + WallGeometry.EPSILON);
        if (Cells.more(b0, b1, c0, c1, 0, 0, MAX_LAYER_BLOCKS)) {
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
    public boolean clear(double x0, double y0, double z0, double x1, double y1, double z1) {
        int ax = (int) Math.floor(Math.min(x0, x1) - TOUCH);
        int ay = (int) Math.floor(Math.min(y0, y1) - TOUCH);
        int az = (int) Math.floor(Math.min(z0, z1) - TOUCH);
        int bx = (int) Math.floor(Math.max(x0, x1) + TOUCH);
        int by = (int) Math.floor(Math.max(y0, y1) + TOUCH);
        int bz = (int) Math.floor(Math.max(z0, z1) + TOUCH);
        if (Cells.more(ax, bx, ay, by, az, bz, MAX_CLEAR_CELLS)) {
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

    /**
     * Largest {@code |d other / d axis|} of a line from the eye box to the target box, the eye before the target in
     * the {@code positive} direction or against it: the largest spread on {@code other} over the smallest gap on
     * {@code axis}, which are independent. Infinite if the boxes overlap on {@code axis}. Along a look, the look's own;
     * 0 without shapes, which alone ask for it.
     */
    private double slope(double[] eye, double[] target, int axis, int other, boolean positive) {
        if (!blocks.shapes()) {
            return 0.0D;
        }
        if (dir != null) {
            return Math.abs(dir[other] / dir[axis]);
        }
        double gap = positive ? target[axis] - eye[axis + 3] : eye[axis] - target[axis + 3];
        if (gap <= 0.0D) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.max(Math.abs(target[other + 3] - eye[other]), Math.abs(eye[other + 3] - target[other])) / gap;
    }

    /**
     * True if lines crossing plane {@code k} (inside layer {@code layer} along {@code axis}) within
     * {@code [bMin, bMax]} on the next axis and {@code [cMin, cMax]} on the one after, grown by {@link WallGeometry#EPSILON}, cross
     * it in solid blocks or, with a view that counts shapes, entered a box of their block's ray shape through its near
     * face ({@link RayShapes#covers}, the lines' slopes bounded by {@code slopeB} and {@code slopeC}); false above
     * {@link #MAX_LAYER_BLOCKS} blocks.
     */
    private boolean cellsSolid(int axis, boolean positive, int layer, double k, double bMin, double bMax, double cMin,
                              double cMax, double slopeB, double slopeC) {
        bMin -= WallGeometry.EPSILON;
        bMax += WallGeometry.EPSILON;
        cMin -= WallGeometry.EPSILON;
        cMax += WallGeometry.EPSILON;
        int b0 = (int) Math.floor(bMin);
        int b1 = (int) Math.floor(bMax);
        int c0 = (int) Math.floor(cMin);
        int c1 = (int) Math.floor(cMax);
        if (Cells.more(b0, b1, c0, c1, 0, 0, MAX_LAYER_BLOCKS)) {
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

    public static String describe(long plane) {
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
}
