package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The blocks' boxes around a move, and how far they let the player's box go. */
final class BoxClip {

    private final PlayerPhysics p;
    private final PlayerBox box;

    final BoxList boxes = new BoxList();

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
        boxes.clear();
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
                    BlockShapes.collect(w, i, j, k, minX, minY, minZ, maxX, maxY, maxZ, boxes);
                }
            }
        }
        BoxList solids = w.solids();
        if (solids != null) {
            boxes.addMeeting(solids, minX, minY, minZ, maxX, maxY, maxZ);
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
        collide(w, minX + Math.min(0, dx), minY + Math.min(0, dy), minZ + Math.min(0, dz),
                maxX + Math.max(0, dx), maxY + Math.max(0, dy), maxZ + Math.max(0, dz));
        dropGrazed(minX + Math.min(0, dx), minY + Math.min(0, dy), minZ + Math.min(0, dz),
                maxX + Math.max(0, dx), maxY + Math.max(0, dy), maxZ + Math.max(0, dz));
        collideBoxes(minX, minY, minZ, maxX, maxY, maxZ, dx, dy, dz);
    }

    /**
     * 1.14+: a shape the query box reaches into by 1.0E-7 or less is not collided with ({@code Shapes.joinIsNotEmpty}
     * takes edges that close as one), so a move may end that far inside it. 1.16+ asks a full cube exactly.
     */
    void dropGrazed(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        boolean exactCubes = p.protocol >= Protocols.V1_16;
        for (int i = boxes.size() - 1; i >= 0; i--) {
            double over = Math.min(Math.min(Math.min(maxX - boxes.minX(i), boxes.maxX(i) - minX),
                    Math.min(maxY - boxes.minY(i), boxes.maxY(i) - minY)),
                    Math.min(maxZ - boxes.minZ(i), boxes.maxZ(i) - minZ));
            if (over <= 1.0E-7D && !(exactCubes && boxes.cube(i))) {
                boxes.remove(i);
            }
        }
    }

    /**
     * 1.14+ {@code Entity.collideWithShapes} against {@link #boxes}: y first, then z before x if {@code |x| < |z|}
     * (else x, then z); an axis of 0 is not collided, and {@code Shapes.collide} answers 0 for a move under 1.0E-7
     * once a box is in the list.
     */
    void collideBoxes(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                              double dx, double dy, double dz) {
        int n = boxes.size();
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
            for (int i = 0; i < n; i++) {
                if (Math.abs(dy) < 1.0E-7D) {
                    dy = 0.0D;
                    break;
                }
                dy = yOffset(i, minX, minY, minZ, maxX, maxY, maxZ, dy);
            }
            if (dy != 0.0D) {
                minY += dy;
                maxY += dy;
            }
        }
        boolean zFirst = Math.abs(dx) < Math.abs(dz);
        if (zFirst && dz != 0.0D) {
            for (int i = 0; i < n; i++) {
                if (Math.abs(dz) < 1.0E-7D) {
                    dz = 0.0D;
                    break;
                }
                dz = zOffset(i, minX, minY, minZ, maxX, maxY, maxZ, dz);
            }
            if (dz != 0.0D) {
                minZ += dz;
                maxZ += dz;
            }
        }
        if (dx != 0.0D) {
            for (int i = 0; i < n; i++) {
                if (Math.abs(dx) < 1.0E-7D) {
                    dx = 0.0D;
                    break;
                }
                dx = xOffset(i, minX, minY, minZ, maxX, maxY, maxZ, dx);
            }
            if (!zFirst && dx != 0.0D) {
                minX += dx;
                maxX += dx;
            }
        }
        if (!zFirst && dz != 0.0D) {
            for (int i = 0; i < n; i++) {
                if (Math.abs(dz) < 1.0E-7D) {
                    dz = 0.0D;
                    break;
                }
                dz = zOffset(i, minX, minY, minZ, maxX, maxY, maxZ, dz);
            }
        }
        this.dx = dx;
        this.dy = dy;
        this.dz = dz;
    }
}
