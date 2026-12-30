package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The blocks' boxes around a move, and how far they let the player's box go. */
final class BoxClip {

    private static final int X = 0;
    private static final int Y = 1;
    private static final int Z = 2;
    /** {@code Shapes.collide}: a move this short is none. */
    private static final double TINY = 1.0E-7D;

    private final PlayerPhysics p;
    private final PlayerBox box;

    final BoxList boxes = new BoxList();
    /** Where the entities begin in them, after the blocks. */
    private int solidsFrom;

    /** The move is along one axis, by a client before 1.18. */
    private boolean alone;

    /** Result of {@link #collideBoxes}. */
    double dx;
    double dy;
    double dz;

    BoxClip(PlayerPhysics p, PlayerBox box) {
        this.p = p;
        this.box = box;
        boxes.asker = p;
    }

    /** {@code World.getCollidingBoundingBoxes} for the query box (blocks only). */
    void collide(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                         double maxZ) {
        gather(w, w.solids(), minX, minY, minZ, maxX, maxY, maxZ, null);
    }

    /** {@link #collide} without the entities that stand in the way, for what asks the blocks alone. */
    void blocks(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        gather(w, null, minX, minY, minZ, maxX, maxY, maxZ, null);
    }

    /** {@link #collide} without the blocks the query only grazes. {@code heights}: gets those of what is left. */
    void meet(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
              StepHeights heights) {
        gather(w, w.solids(), minX, minY, minZ, maxX, maxY, maxZ, heights);
        for (int i = solidsFrom - 1; i >= 0; i--) {
            if (grazes(i, minX, minY, minZ, maxX, maxY, maxZ)) {
                boxes.remove(i);
            }
        }
    }

    private void gather(BlockStates w, BoxList solids, double minX, double minY, double minZ, double maxX,
                        double maxY, double maxZ, StepHeights heights) {
        boxes.clear();
        if (box.pastX) {
            // Also the blocks the client's box is in by an ulp, where the one built from the position ends on them.
            minX -= PlayerBox.TOUCH;
            maxX += PlayerBox.TOUCH;
        }
        if (box.pastZ) {
            minZ -= PlayerBox.TOUCH;
            maxZ += PlayerBox.TOUCH;
        }
        int x0 = PlayerPhysics.floor(minX);
        int x1 = PlayerPhysics.floor(maxX + 1.0D);
        int y0 = PlayerPhysics.floor(minY) - 1;
        int y1 = PlayerPhysics.floor(maxY + 1.0D);
        int z0 = PlayerPhysics.floor(minZ);
        int z1 = PlayerPhysics.floor(maxZ + 1.0D);
        for (int i = x0; i < x1; i++) {
            for (int k = z0; k < z1; k++) {
                int wall = w.borderWall(i, k);
                if (wall != 0) {
                    borderColumn(wall, i, k, y0, y1, minX, minY, minZ, maxX, maxY, maxZ);
                    continue;
                }
                for (int j = y0; j < y1; j++) {
                    int first = boxes.size();
                    BlockShapes.collect(w, i, j, k, minX, minY, minZ, maxX, maxY, maxZ, boxes);
                    if (heights != null && meets(first, minX, minY, minZ, maxX, maxY, maxZ)) {
                        if (boxes.cube(first)) {
                            heights.box(j, j + 1);
                        } else {
                            heights.block(w, i, j, k);
                        }
                    }
                }
            }
        }
        solidsFrom = boxes.size();
        if (solids != null) {
            // EntityGetter.getEntityCollisions asks a hair around the box, and drops none it only grazes.
            double hair = Protocols.modernCollision(p.protocol) ? 1.0E-7D : 0.0D;
            boxes.addMeeting(solids, minX - hair, minY - hair, minZ - hair, maxX + hair, maxY + hair, maxZ + hair);
            for (int i = solidsFrom; heights != null && i < boxes.size(); i++) {
                heights.box(boxes.minY(i), boxes.maxY(i));
            }
            if (solids.grazes(p.x, box.minY, p.z)) {
                boxes.markUncertain();
            }
        }
        if (boxes.uncertain()) {
            p.uncertain = true;
        }
    }

    /** A column of the world border's wall ({@link BlockStates#borderWall}): stone boxes, or not known. */
    void borderColumn(int wall, int i, int k, int y0, int y1, double minX, double minY, double minZ,
                              double maxX, double maxY, double maxZ) {
        if (wall < 0) {
            boxes.markUncertain();
            return;
        }
        if (i + 1 <= minX || i >= maxX || k + 1 <= minZ || k >= maxZ) {
            return;
        }
        for (int j = y0; j < y1; j++) {
            if (j + 1 > minY && j < maxY) {
                boxes.add(i, j, k, i + 1, j + 1, k + 1);
            }
        }
    }

    /**
     * {@code getCollidingBoundingBoxes(...).isEmpty()} for a box offset from the player's: boxes that reach into it by
     * no more than {@link PlayerBox#TOUCH} do not count, except along an axis with the client's own box ({@link
     * PlayerBox#exactX}). The client's box ends exactly on a block it was clipped to; rebuilt from the position it can
     * reach an ulp into that block (a player held against a wall over the edge of the block below would otherwise find
     * it under the box and not be held by sneaking).
     */
    boolean empty(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                          double maxZ) {
        collide(w, minX, minY, minZ, maxX, maxY, maxZ);
        double hx = box.marginX;
        double hy = box.marginY;
        double hz = box.marginZ;
        for (int i = 0; i < boxes.size(); i++) {
            if (maxX > boxes.minX(i) + hx && minX < boxes.maxX(i) - hx && maxY > boxes.minY(i) + hy
                    && minY < boxes.maxY(i) - hy && maxZ > boxes.minZ(i) + hz && minZ < boxes.maxZ(i) - hz) {
                return false;
            }
        }
        return true;
    }

    double yOffset(int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           double d) {
        double hx = box.marginX;
        double hy = box.marginY;
        double hz = box.marginZ;
        if (maxX > boxes.minX(i) + hx && minX < boxes.maxX(i) - hx
                && maxZ > boxes.minZ(i) + hz && minZ < boxes.maxZ(i) - hz) {
            if (d > 0.0D && maxY <= boxes.minY(i) + hy) {
                double e = boxes.minY(i) - maxY;
                if (e < d) {
                    d = e;
                }
            } else if (d < 0.0D && minY >= boxes.maxY(i) - hy) {
                double e = boxes.maxY(i) - minY;
                if (e > d) {
                    d = e;
                }
            }
        }
        return d;
    }

    double xOffset(int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           double d) {
        double hx = box.marginX;
        double hy = box.marginY;
        double hz = box.marginZ;
        if (maxY > boxes.minY(i) + hy && minY < boxes.maxY(i) - hy
                && maxZ > boxes.minZ(i) + hz && minZ < boxes.maxZ(i) - hz) {
            if (d > 0.0D && maxX <= boxes.minX(i) + hx) {
                double e = boxes.minX(i) - maxX;
                if (e < d) {
                    d = e;
                }
            } else if (d < 0.0D && minX >= boxes.maxX(i) - hx) {
                double e = boxes.maxX(i) - minX;
                if (e > d) {
                    d = e;
                }
            }
        }
        return d;
    }

    double zOffset(int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           double d) {
        double hx = box.marginX;
        double hy = box.marginY;
        double hz = box.marginZ;
        if (maxX > boxes.minX(i) + hx && minX < boxes.maxX(i) - hx
                && maxY > boxes.minY(i) + hy && minY < boxes.maxY(i) - hy) {
            if (d > 0.0D && maxZ <= boxes.minZ(i) + hz) {
                double e = boxes.minZ(i) - maxZ;
                if (e < d) {
                    d = e;
                }
            } else if (d < 0.0D && minZ >= boxes.maxZ(i) - hz) {
                double e = boxes.maxZ(i) - minZ;
                if (e > d) {
                    d = e;
                }
            }
        }
        return d;
    }

    /**
     * 1.14+ {@code Entity.collideBoundingBox}: the boxes in the box grown along the move, then
     * {@link #collideBoxes}. A move of zero is not collided.
     */
    void collideAll(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                            double maxZ, double dx, double dy, double dz) {
        if (dx == 0.0D && dy == 0.0D && dz == 0.0D) {
            this.dx = 0.0D;
            this.dy = 0.0D;
            this.dz = 0.0D;
            return;
        }
        meet(w, minX + Math.min(0, dx), minY + Math.min(0, dy), minZ + Math.min(0, dz),
                maxX + Math.max(0, dx), maxY + Math.max(0, dy), maxZ + Math.max(0, dz), null);
        collideBoxes(minX, minY, minZ, maxX, maxY, maxZ, dx, dy, dz);
    }

    /**
     * 1.14+: a shape the query box reaches into by 1.0E-7 or less is not collided with ({@code Shapes.joinIsNotEmpty}
     * takes edges that close as one), so a move may end that far inside it. 1.16+ asks a full cube exactly.
     */
    private boolean grazes(int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double over = Math.min(Math.min(Math.min(maxX - boxes.minX(i), boxes.maxX(i) - minX),
                Math.min(maxY - boxes.minY(i), boxes.maxY(i) - minY)),
                Math.min(maxZ - boxes.minZ(i), boxes.maxZ(i) - minZ));
        return over <= 1.0E-7D && !(p.protocol >= Protocols.V1_16 && boxes.cube(i));
    }

    /** Any of the boxes from {@code first} on, those of one shape. */
    private boolean meets(int first, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        for (int i = first; i < boxes.size(); i++) {
            if (!grazes(i, minX, minY, minZ, maxX, maxY, maxZ)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 1.14+ {@code Entity.collideWithShapes} against {@link #boxes}: y first, then z before x if {@code |x| < |z|}
     * (else x, then z); an axis of 0 is not collided, and {@code Shapes.collide} answers 0 for a move under 1.0E-7
     * once a box is in the list.
     */
    void collideBoxes(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                              double dx, double dy, double dz) {
        // Entity.collideBoundingBoxHeuristically: a move along one axis is measured from each block. The last bit of it
        // decides whether a step went farther than the wall beside it, and with that the on-ground.
        alone = p.protocol < Protocols.V1_18 && (dx != 0.0D ? 1 : 0) + (dy != 0.0D ? 1 : 0) + (dz != 0.0D ? 1 : 0) == 1;
        if (p.protocol < Protocols.V1_18) {
            // The world border's shape was always in the list, so any move under 1.0E-7 is none.
            if (Math.abs(dy) < 1.0E-7D) {
                dy = 0.0D;
            }
            if (Math.abs(dx) < 1.0E-7D) {
                dx = 0.0D;
            }
            if (Math.abs(dz) < 1.0E-7D) {
                dz = 0.0D;
            }
        }
        if (dy != 0.0D) {
            dy = along(Y, minX, minY, minZ, maxX, maxY, maxZ, dy);
            minY += dy;
            maxY += dy;
        }
        boolean zFirst = Math.abs(dx) < Math.abs(dz);
        if (zFirst && dz != 0.0D) {
            dz = along(Z, minX, minY, minZ, maxX, maxY, maxZ, dz);
            minZ += dz;
            maxZ += dz;
        }
        if (dx != 0.0D) {
            dx = along(X, minX, minY, minZ, maxX, maxY, maxZ, dx);
            minX += dx;
            maxX += dx;
        }
        if (!zFirst && dz != 0.0D) {
            dz = along(Z, minX, minY, minZ, maxX, maxY, maxZ, dz);
        }
        this.dx = dx;
        this.dy = dy;
        this.dz = dz;
    }

    /** {@code Shapes.collide}: how far the boxes let the box move by {@code d} along {@code axis}. */
    private double along(int axis, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                         double d) {
        int n = boxes.size();
        if (n > 0 && Math.abs(d) < TINY) {
            return 0.0D;
        }
        double left = d;
        int stop = -1;
        for (int i = 0; i < n; i++) {
            double next = offset(axis, i, minX, minY, minZ, maxX, maxY, maxZ, left);
            if (Math.abs(next) < TINY) {
                return touching(axis, minX, minY, minZ, maxX, maxY, maxZ, d);
            }
            stop = next != left ? i : stop;
            left = next;
        }
        if (stop < 0 || stop >= solidsFrom || !alone) {
            return left;
        }
        return axis == Y ? fromBlock(boxes.minY(stop), boxes.maxY(stop), minY, maxY, d)
                : axis == X ? fromBlock(boxes.minX(stop), boxes.maxX(stop), minX, maxX, d)
                : fromBlock(boxes.minZ(stop), boxes.maxZ(stop), minZ, maxZ, d);
    }

    /** The way to a block's box, by the numbers of a client that moves the player's box into that block's own cube. */
    private static double fromBlock(double low, double high, double min, double max, double d) {
        double block = (double) cell(low, high);
        return d > 0.0D ? low - block - (max - block) : high - block - (min - block);
    }

    /**
     * It rests on (or against) a box but for a rounding, and the client takes that rounding away only if the last block
     * of its list ({@code Cursor3D}: by z, then y, then x) is what stops it: before any other one it answers 0. The bit
     * tells whether a player is in the block below ({@code blockPosition}), such as honey beside the stone it stands on.
     */
    private double touching(int axis, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                            double d) {
        int last = 0;
        int n = boxes.size();
        for (int i = 1; i < n; i++) {
            if (order(i, last) > 0) {
                last = i;
            }
        }
        double left = d;
        for (int i = 0; i < n; i++) {
            double e = offset(axis, i, minX, minY, minZ, maxX, maxY, maxZ, d);
            if (Math.abs(e) < TINY && order(i, last) != 0) {
                return 0.0D;
            }
            left = d < 0.0D ? Math.max(left, e) : Math.min(left, e);
        }
        return left;
    }

    /**
     * How far a box that reaches into the blocks beside it goes up, which {@link #boxes} let go up by {@code up}:
     * {@code VoxelShape.collide} stops it at the next line of a shape its top is inside of.
     */
    double upTo(BlockStates w, StepHeights heights, double minX, double minZ, double maxX, double maxZ, double top,
                double up) {
        double from = top - TINY;
        double end = top + up;
        for (int i = 0; i < solidsFrom; i++) {
            if (boxes.minY(i) < from && boxes.maxY(i) > from && !boxes.cube(i)
                    && maxX > boxes.minX(i) + box.marginX && minX < boxes.maxX(i) - box.marginX
                    && maxZ > boxes.minZ(i) + box.marginZ && minZ < boxes.maxZ(i) - box.marginZ) {
                double inside = Math.min(end, boxes.maxY(i));
                double line = heights.next(p, w, cell(boxes.minX(i), boxes.maxX(i)),
                        cell(boxes.minY(i), boxes.maxY(i)), cell(boxes.minZ(i), boxes.maxZ(i)), from, inside);
                end = line < inside ? line : end;
            }
        }
        double way = end == top + up ? up : end - top;
        return Math.abs(way) < TINY ? 0.0D : way;
    }

    /** Which of two boxes' blocks the client collides with first (negative: {@code i}'s); 0 for one block's. */
    private int order(int i, int j) {
        int c = Integer.compare(cell(boxes.minZ(i), boxes.maxZ(i)), cell(boxes.minZ(j), boxes.maxZ(j)));
        if (c == 0) {
            c = Integer.compare(cell(boxes.minY(i), boxes.maxY(i)), cell(boxes.minY(j), boxes.maxY(j)));
        }
        return c != 0 ? c : Integer.compare(cell(boxes.minX(i), boxes.maxX(i)), cell(boxes.minX(j), boxes.maxX(j)));
    }

    private static int cell(double min, double max) {
        return PlayerPhysics.floor((min + max) * 0.5D);
    }

    private double offset(int axis, int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                          double d) {
        return axis == Y ? yOffset(i, minX, minY, minZ, maxX, maxY, maxZ, d)
                : axis == X ? xOffset(i, minX, minY, minZ, maxX, maxY, maxZ, d)
                : zOffset(i, minX, minY, minZ, maxX, maxY, maxZ, d);
    }
}
