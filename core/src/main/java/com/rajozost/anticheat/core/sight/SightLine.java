package com.rajozost.anticheat.core.sight;

/**
 * Whether one player may see another, for hiding those it cannot: hidden only while full opaque blocks stop every line
 * from every point the viewer's eye can be at ({@link EyeReach}) to every point of the target's box
 * ({@link WallGeometry}). When in doubt, visible. A single ray would hide a player whose arm shows at a corner, and show it
 * a round trip late.
 *
 * <p>One per viewer and target. {@link BlockView#solid} must be true only for a block nobody sees through: not glass, not
 * leaves, not a block the client may not have.
 */
public final class SightLine {

    /**
     * A target in plain sight is asked about again after this many calls, twice as many each time it still is, up to
     * {@link #MOST_SEEN_CALLS}: hiding it late does no harm, and on an open field nobody is ever hidden.
     */
    static final int SEEN_CALLS = 1;
    static final int MOST_SEEN_CALLS = 4;
    /** Most blocks on one plane; a larger opening counts as visible. */
    private static final int MAX_CELLS = 144;
    /** Block borders a free line may cross: beyond the distance players are sent at. */
    private static final int MAX_STEPS = 256;

    /** What the proofs of one thread share. */
    public static final class Scratch implements WallGeometry.Blocker {
        private final WallGeometry.Scratch splits = new WallGeometry.Scratch();
        private final double[] rect = new double[4];
        private BlockView blocks;

        /** The nearest layer of blocks that stops every line, tried at its near face. */
        @Override
        public long block(double[] eye, double[] part) {
            for (int axis = 0; axis < 3; axis++) {
                if (part[axis] > eye[axis + 3]) {
                    int last = (int) Math.floor(part[axis]);
                    for (int layer = (int) Math.ceil(eye[axis + 3]); layer <= last; layer++) {
                        if (stops(eye, part, axis, layer, layer)) {
                            return code(axis, true, layer);
                        }
                    }
                } else if (part[axis + 3] < eye[axis]) {
                    int last = (int) Math.ceil(part[axis + 3]) - 1;
                    for (int layer = (int) Math.floor(eye[axis]) - 1; layer >= last; layer--) {
                        if (stops(eye, part, axis, layer, layer + 1)) {
                            return code(axis, false, layer);
                        }
                    }
                }
            }
            return WallGeometry.NONE;
        }

        private boolean stops(double[] eye, double[] part, int axis, int layer, int plane) {
            WallGeometry.lines(eye, part, axis, plane, plane, rect);
            return covered(axis, layer, rect[0], rect[1], rect[2], rect[3], MAX_CELLS, blocks);
        }

        /** Whether the layer that hid the whole target last time still does. */
        private boolean still(double[] eye, double[] target, long code) {
            int axis = (int) (code & 3L);
            boolean positive = (code & 4L) != 0L;
            int layer = (int) (code >> 3);
            int plane = positive ? layer : layer + 1;
            boolean between = positive ? plane >= eye[axis + 3] && plane <= target[axis]
                    : plane <= eye[axis] && plane >= target[axis + 3];
            return between && stops(eye, target, axis, layer, plane);
        }

        private static long code(int axis, boolean positive, int layer) {
            return (long) layer << 3 | (positive ? 4L : 0L) | axis;
        }
    }

    /** The layer that hid the target last, or {@link WallGeometry#NONE}. */
    private long wall = WallGeometry.NONE;
    private int skip;
    private int seenCalls = SEEN_CALLS;

    /**
     * The cheap question, asked before {@link #hidden}: true if the target is in plain sight from the eye at a point, or
     * was a moment ago. One free line is enough, and costs far less than a proof that fails. {@code target} as there.
     */
    public boolean seen(double eyeX, double eyeY, double eyeZ, double[] target, BlockView opaque) {
        if (skip > 0) {
            skip--;
            return true;
        }
        if (wall != WallGeometry.NONE) {
            return false; // the wall of the last time is asked first
        }
        double x = (target[0] + target[3]) * 0.5D;
        double z = (target[2] + target[5]) * 0.5D;
        if (free(eyeX, eyeY, eyeZ, x, target[4] - 0.1D, z, opaque)
                || free(eyeX, eyeY, eyeZ, x, (target[1] + target[4]) * 0.5D, z, opaque)) {
            skip = seenCalls;
            seenCalls = Math.min(MOST_SEEN_CALLS, seenCalls * 2);
            return true;
        }
        return false;
    }

    /**
     * True if the target, not {@link #seen}, may be hidden now. {@code eye} is the box from {@link EyeReach}, {@code
     * target} the box around all places the client may draw the target at, both {@code minX, minY, minZ, maxX, maxY, maxZ}.
     */
    public boolean hidden(double[] eye, double[] target, BlockView opaque, Scratch scratch) {
        seenCalls = SEEN_CALLS;
        scratch.blocks = opaque;
        if (wall != WallGeometry.NONE && scratch.still(eye, target, wall)) {
            return true;
        }
        wall = WallGeometry.firstCode(eye, target, scratch, true, scratch.splits);
        return wall != WallGeometry.NONE;
    }

    /** Whether every block of {@code layer} in the rectangle on the two other axes (in the order after it) is solid. */
    static boolean covered(int axis, int layer, double bMin, double bMax, double cMin, double cMax, int maxCells,
                           BlockView blocks) {
        int b0 = (int) Math.floor(bMin - WallGeometry.EPSILON);
        int b1 = (int) Math.floor(bMax + WallGeometry.EPSILON);
        int c0 = (int) Math.floor(cMin - WallGeometry.EPSILON);
        int c1 = (int) Math.floor(cMax + WallGeometry.EPSILON);
        if ((b1 - (long) b0 + 1L) * (c1 - (long) c0 + 1L) > maxCells) {
            return false;
        }
        for (int b = b0; b <= b1; b++) {
            for (int c = c0; c <= c1; c++) {
                if (!(axis == 0 ? blocks.solid(layer, b, c, 0L) : axis == 1 ? blocks.solid(c, layer, b, 0L)
                        : blocks.solid(b, c, layer, 0L))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** True if no solid block lies on the line between two points: every cell it passes is asked. */
    static boolean free(double ax, double ay, double az, double bx, double by, double bz, BlockView blocks) {
        int x = (int) Math.floor(ax);
        int y = (int) Math.floor(ay);
        int z = (int) Math.floor(az);
        double dx = bx - ax;
        double dy = by - ay;
        double dz = bz - az;
        double nextX = border(ax, x, dx);
        double nextY = border(ay, y, dy);
        double nextZ = border(az, z, dz);
        for (int i = 0; i < MAX_STEPS; i++) {
            if (blocks.solid(x, y, z, 0L)) {
                return false;
            }
            if (nextX > 1.0D && nextY > 1.0D && nextZ > 1.0D) {
                return true;
            }
            if (nextX <= nextY && nextX <= nextZ) {
                x += dx > 0.0D ? 1 : -1;
                nextX += Math.abs(1.0D / dx);
            } else if (nextY <= nextZ) {
                y += dy > 0.0D ? 1 : -1;
                nextY += Math.abs(1.0D / dy);
            } else {
                z += dz > 0.0D ? 1 : -1;
                nextZ += Math.abs(1.0D / dz);
            }
        }
        return false;
    }

    /** How far along the line (0 to 1) it leaves its first cell on one axis. */
    private static double border(double from, int cell, double d) {
        if (d == 0.0D) {
            return Double.POSITIVE_INFINITY;
        }
        return ((d > 0.0D ? cell + 1.0D : cell) - from) / d;
    }
}
