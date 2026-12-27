package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.check.wall.BlockView;

/** Main thread: PhaseA (into a full cube) and PhaseB (through one) over the cells {@link BlockView} counts as walls. */
final class CubeSweep extends Sweep {
    private BlockView view;
    private long acked;

    CubeSweep(PlayerBox box, Reference from, BlockHit hit) {
        super(box, from, hit);
    }

    void in(BlockView blocks, long ackedTransaction) {
        view = blocks;
        acked = ackedTransaction;
    }

    /**
     * PhaseA: a full cube the box at {@code x, y, z} overlaps by more than {@code EPSILON + margin} on every axis,
     * that the reference box does not overlap. Only cells outside the reference box are looked up.
     */
    boolean into(double x, double y, double z, double margin) {
        double t = EPSILON + Math.max(0.0D, margin);
        double minX = x - box.half;
        double maxX = x + box.half;
        double maxY = y + box.height;
        double minZ = z - box.half;
        double maxZ = z + box.half;
        int x1 = last(maxX, t);
        int y0 = first(y, t);
        int y1 = last(maxY, t);
        int z0 = first(minZ, t);
        int z1 = last(maxZ, t);
        boolean found = false;
        double deepest = 0.0D;
        for (int bx = first(minX, t); bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    if (from.touches(bx, by, bz) || !view.solid(bx, by, bz, acked)) {
                        continue;
                    }
                    double depth = Math.min(span(minX, maxX, bx, bx + 1.0D), Math.min(span(y, maxY, by, by + 1.0D),
                            span(minZ, maxZ, bz, bz + 1.0D)));
                    if (!found || depth > deepest) {
                        found = true;
                        deepest = depth;
                        hit.at(bx, by, bz);
                    }
                }
            }
        }
        if (found) {
            hit.depth = deepest;
        }
        return found;
    }

    /** {@code EntityPlayerSP.onLivingUpdate}: true if a client at {@code x, y, z} may be pushed out of a full cube. */
    boolean pushes(double x, double y, double z) {
        double reach = 0.7D * box.half;
        int by = (int) Math.floor(y + 0.5D);
        for (int i = 0; i < 4; i++) {
            int bx = (int) Math.floor((i & 1) == 0 ? x - reach : x + reach);
            int bz = (int) Math.floor((i & 2) == 0 ? z - reach : z + reach);
            if (view.solid(bx, by, bz, acked) || view.solid(bx, by + 1, bz, acked)) {
                return true;
            }
        }
        return false;
    }

    /** The fewest cells are swept at the lowest lift and at the lift that just clears the cell layer at the feet. */
    @Override
    boolean stepClear(double lowest) {
        double layer = Math.ceil(from.y) - from.y;
        boolean higher = layer > lowest && layer <= box.maxStep;
        return stepClearAt(lowest, false) || higher && stepClearAt(layer, false)
                || box.zFirst && (stepClearAt(lowest, true) || higher && stepClearAt(layer, true));
    }

    @Override
    boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double reach) {
        int x0 = first(minX, reach);
        int x1 = last(maxX, reach);
        int y0 = first(minY, reach);
        int y1 = last(maxY, reach);
        int z0 = first(minZ, reach);
        int z1 = last(maxZ, reach);
        if (tooLarge(x0, x1, y0, y1, z0, z1)) {
            return true;
        }
        for (int bx = x0; bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    if (from.touches(bx, by, bz)
                            || touchesTarget(bx, by, bz, bx + 1.0D, by + 1.0D, bz + 1.0D)
                            || !view.solid(bx, by, bz, acked)) {
                        continue;
                    }
                    hit.at(bx, by, bz);
                    return false;
                }
            }
        }
        return true;
    }
}
