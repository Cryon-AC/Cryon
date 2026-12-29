package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.util.Cells;

/**
 * Main thread: the boxes one tick can sweep from the reference to a claimed position. {@code Entity.moveEntity} (1.8.9)
 * moves the box along y, then x, then z, or steps: up, x, z, down. Newer clients also try z before x.
 * {@link CubeSweep} looks for full cubes in the way, {@link ShapeSweep} for every collision box.
 */
abstract class Sweep {
    /** Double rounding of the client's box offsets (at most 1.3E-14 measured on the corpus). */
    static final double EPSILON = 1.0E-7D;
    /** A sweep that covers more block cells than this is not judged (no 1.8 move is that long). */
    private static final int MAX_CELLS = 4096;

    final PlayerBox box;
    final Reference from;
    final BlockHit hit;
    /** The position being judged. */
    private double toX;
    private double toY;
    private double toZ;
    private double dx;
    private double dy;
    private double dz;
    /** How far a cell or box must reach into a sweep to count. */
    private double slack;

    Sweep(PlayerBox box, Reference from, BlockHit hit) {
        this.box = box;
        this.from = from;
        this.hit = hit;
    }

    /**
     * True if every path one tick can take from the reference to {@code x, y, z} is blocked by something neither end
     * overlaps: the first one is the hit. {@code step}: the move may be a step.
     */
    final boolean through(double x, double y, double z, double reach, boolean step) {
        toX = x;
        toY = y;
        toZ = z;
        dx = x - from.x;
        dy = y - from.y;
        dz = z - from.z;
        slack = reach;
        if (pathClear(0.0D, false, false) || box.zFirst && pathClear(0.0D, false, true)) {
            return false;
        }
        int bx = hit.x;
        int by = hit.y;
        int bz = hit.z;
        if (box.mayStep(step, dy, slack) && stepClear(box.lowestLift(dy))) {
            return false;
        }
        hit.at(bx, by, bz);
        return true;
    }

    /** True if a step's path is clear at some height from {@code lowest} to the highest the client lifts. */
    abstract boolean stepClear(double lowest);

    /** True if the sweep of this box meets nothing outside both ends, or sets {@link #hit}. */
    abstract boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double reach);

    /** A step up by {@code lift}, across, and down to the final height. */
    final boolean stepClearAt(double lift, boolean zx) {
        return pathClear(lift, true, zx);
    }

    /** One path's sweeps, from the reference box. {@code zx}: z before x (1.14+ when {@code abs(x) < abs(z)}). */
    private boolean pathClear(double lift, boolean step, boolean zx) {
        double minX = from.x - box.half;
        double minY = from.y;
        double minZ = from.z - box.half;
        double up = step ? lift : dy;
        if (!sweepClear(minX, minY, minZ, 1, up)) {
            return false;
        }
        minY += up;
        if (zx) {
            if (!sweepClear(minX, minY, minZ, 2, dz)) {
                return false;
            }
            minZ += dz;
        }
        if (!sweepClear(minX, minY, minZ, 0, dx)) {
            return false;
        }
        minX += dx;
        if (!zx) {
            if (!sweepClear(minX, minY, minZ, 2, dz)) {
                return false;
            }
            minZ += dz;
        }
        return !step || sweepClear(minX, minY, minZ, 1, (from.y + dy) - minY);
    }

    /** The box at {@code min*} moved {@code d} along {@code axis} (0 x, 1 y, 2 z). */
    private boolean sweepClear(double minX, double minY, double minZ, int axis, double d) {
        if (d == 0.0D) {
            return true;
        }
        double w = 2.0D * box.half;
        double maxX = minX + w;
        double maxY = minY + box.height;
        double maxZ = minZ + w;
        double back = Math.min(0.0D, d);
        double ahead = Math.max(0.0D, d);
        if (axis == 0) {
            return clear(minX + back, minY, minZ, maxX + ahead, maxY, maxZ, slack);
        }
        if (axis == 1) {
            return clear(minX, minY + back, minZ, maxX, maxY + ahead, maxZ, slack);
        }
        return clear(minX, minY, minZ + back, maxX, maxY, maxZ + ahead, slack);
    }

    /** Too many cells: not judged, counts as clear. */
    static boolean tooLarge(int x0, int x1, int y0, int y1, int z0, int z1) {
        return Cells.more(x0, x1, y0, y1, z0, z1, MAX_CELLS);
    }

    /**
     * True if the box at the position being judged is in this one: the rule about ends' business. The lowest box, as
     * there: a taller pose that ends in the block went through it as well.
     */
    final boolean touchesTarget(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return span(toX - box.half, toX + box.half, minX, maxX) > EPSILON
                && span(toY, toY + box.height, minY, maxY) > EPSILON
                && span(toZ - box.half, toZ + box.half, minZ, maxZ) > EPSILON;
    }

    /** Overlap of {@code [min, max]} with {@code [bMin, bMax]} (negative: apart). */
    static double span(double min, double max, double bMin, double bMax) {
        return Math.min(max, bMax) - Math.max(min, bMin);
    }

    /** The lowest cell that {@code [min, ...]} reaches into by more than {@code reach}. */
    static int first(double min, double reach) {
        double v = min + reach;
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    /** The highest cell that {@code [..., max]} reaches into by more than {@code reach}. */
    static int last(double max, double reach) {
        double v = max - reach;
        int i = (int) v;
        return (v > i ? i + 1 : i) - 1;
    }
}
