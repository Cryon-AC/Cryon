package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.sight.BlockView;

/** Main thread: PhaseC (into a collision box) and PhaseD (through one) over every shape of the client's version. */
final class ShapeSweep extends Sweep {
    private final ArrivedBlock arrived;
    private final CertainShapes shapes;
    private final BoxList boxes;
    private BlockView view;
    private PredictionWorld world;
    private long acked;

    ShapeSweep(PlayerBox box, Reference from, BlockHit hit, CertainShapes shapes, ArrivedBlock arrived) {
        super(box, from, hit);
        this.arrived = arrived;
        this.shapes = shapes;
        this.boxes = shapes.boxes;
    }

    /** {@code blocks}: the cells that are PhaseA's (null: none). */
    void in(BlockView blocks, PredictionWorld shapeWorld, long ackedTransaction) {
        view = blocks;
        world = shapeWorld;
        acked = ackedTransaction;
    }

    /**
     * PhaseC: a collision box of a block the client certainly has that the box at {@code x, y, z} overlaps by more
     * than {@code EPSILON + margin} on every axis and the reference box does not overlap ({@link Reference#opens}).
     */
    boolean into(double x, double y, double z, double margin) {
        double t = EPSILON + Math.max(0.0D, margin);
        double minX = x - box.half;
        double maxX = x + box.half;
        double maxY = y + box.height;
        double minZ = z - box.half;
        double maxZ = z + box.half;
        int x1 = last(maxX, t);
        // Fences, walls and gates reach 0.5 above their cell.
        int y0 = first(y, t) - 1;
        int y1 = last(maxY, t);
        int z0 = first(minZ, t);
        int z1 = last(maxZ, t);
        boolean found = false;
        double deepest = 0.0D;
        for (int bx = first(minX, t); bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    if (view != null && view.solid(bx, by, bz, acked)
                            || !shapes.collect(world, bx, by, bz, minX, y, minZ, maxX, maxY, maxZ)) {
                        continue;
                    }
                    for (int i = 0; i < boxes.size(); i++) {
                        double depth = Math.min(Math.min(span(minX, maxX, boxes.minX(i), boxes.maxX(i)),
                                span(y, maxY, boxes.minY(i), boxes.maxY(i))),
                                span(minZ, maxZ, boxes.minZ(i), boxes.maxZ(i)));
                        if (depth <= t || from.touches(boxes, i) || from.opens(boxes, i)
                                || arrived.shape(bx, by, bz, boxes, i) || arrived.turned(bx, by, bz)) {
                            continue;
                        }
                        if (!found || depth > deepest) {
                            found = true;
                            deepest = depth;
                            hit.at(bx, by, bz);
                        }
                    }
                }
            }
        }
        if (found) {
            hit.depth = deepest;
        }
        return found;
    }

    /**
     * Tried at the lowest lift, then at the top of each box that blocks it at the feet, up to 0.6: a lift between two
     * of those sweeps the same boxes or more.
     */
    @Override
    boolean stepClear(double lowest) {
        double lift = lowest;
        for (int tries = 0; tries < 8 && lift <= box.maxStep; tries++) {
            if (stepClearAt(lift, false)) {
                return true;
            }
            double next = hit.top - from.y;
            if (box.zFirst) {
                if (stepClearAt(lift, true)) {
                    return true;
                }
                // The lower of the two blockers' tops above this lift.
                double other = hit.top - from.y;
                if (other > lift + 1.0E-9D && (!(next > lift + 1.0E-9D) || other < next)) {
                    next = other;
                }
            }
            if (!(next > lift + 1.0E-9D)) {
                break;
            }
            lift = next;
        }
        return false;
    }

    @Override
    boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double reach) {
        int x0 = first(minX, reach);
        int x1 = last(maxX, reach);
        int y0 = first(minY, reach) - 1;
        int y1 = last(maxY, reach);
        int z0 = first(minZ, reach);
        int z1 = last(maxZ, reach);
        if (tooLarge(x0, x1, y0, y1, z0, z1)) {
            return true;
        }
        for (int bx = x0; bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    if (!shapes.collect(world, bx, by, bz, minX, minY, minZ, maxX, maxY, maxZ)) {
                        continue;
                    }
                    for (int i = 0; i < boxes.size(); i++) {
                        if (span(minX, maxX, boxes.minX(i), boxes.maxX(i)) <= reach
                                || span(minY, maxY, boxes.minY(i), boxes.maxY(i)) <= reach
                                || span(minZ, maxZ, boxes.minZ(i), boxes.maxZ(i)) <= reach
                                || from.touches(boxes, i) || arrived.turned(bx, by, bz)
                                || touchesTarget(boxes.minX(i), boxes.minY(i), boxes.minZ(i), boxes.maxX(i),
                                boxes.maxY(i), boxes.maxZ(i))) {
                            continue;
                        }
                        hit.at(bx, by, bz);
                        hit.top = boxes.maxY(i);
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
