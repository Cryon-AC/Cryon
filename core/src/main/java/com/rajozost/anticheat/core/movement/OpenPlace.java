package com.rajozost.anticheat.core.movement;

/** The blocks around a client, for {@link OpenWay}: which faces may stop it, how the floor slides, what holds it. */
final class OpenPlace {

    private static final double NEAR = 0.05D;
    /** A sneaking client held at an edge wanted to go no further than this. */
    private static final double AHEAD = 0.3D;
    private static final double HAIR = 1.0E-7D;
    /** {@code Entity.doBlockCollisions}: a block is met this far inside the box. */
    private static final double INSIDE = 0.001D;
    /** Where the client looks for a block it is in: 0.35 of its width from the middle. */
    private static final double PUSHED = 0.6D * 0.35D;
    /** Soul sand pushes from its whole cell; its box is this much lower. */
    private static final double SUNK = 0.125D;
    private static final int MAX_COLUMNS = 25;
    private static final int LILY_PAD = 111;
    private static final int SOUL_SAND = 88;
    private static final int WEB = 30;
    private static final double R = PlayerPhysics.HALF_WIDTH;

    private final BoxList boxes = new BoxList();
    /** Where a block may stop the player's centre on its way west, east, north and south; NaN if none is there. */
    double westFace;
    double eastFace;
    double northFace;
    double southFace;
    /** {@code Block.slipperiness} under every place the tick may have begun. */
    float slipperiness;
    /** The floor may end under the player: a sneak may hold it there. */
    boolean edge;
    /** Cobwebs and soul sand the player is in at the end: at least and at most. */
    int websLeast;
    int websMost;
    int soulLeast;
    int soulMost;

    /**
     * Looks at the blocks for a tick between the two ranges of places (the feet's centre). {@code ground}: it began on
     * the ground. False if something there moves a player in another way or is not known.
     */
    boolean look(BlockStates w, OpenRange from, OpenRange to, boolean ground) {
        double x0 = Math.min(from.x0, to.x0) - R;
        double x1 = Math.max(from.x1, to.x1) + R;
        double z0 = Math.min(from.z0, to.z0) - R;
        double z1 = Math.max(from.z1, to.z1) + R;
        double y0 = Math.min(from.y0, to.y0);
        // What is above the head stops a step, which lifts it 0.6.
        double y1 = Math.max(from.y1, to.y1) + PlayerPhysics.HEIGHT + (ground ? (double) 0.6F : 0.0D);
        int bx0 = PlayerPhysics.floor(x0 - NEAR);
        int bx1 = PlayerPhysics.floor(x1 + NEAR);
        int bz0 = PlayerPhysics.floor(z0 - NEAR);
        int bz1 = PlayerPhysics.floor(z1 + NEAR);
        websLeast = 0;
        websMost = 0;
        soulLeast = 0;
        soulMost = 0;
        if (!(x1 - x0 < 8.0D) || !(z1 - z0 < 8.0D) || !(y1 - y0 < 8.0D)
                || (bx1 - bx0 + 1) * (bz1 - bz0 + 1) > MAX_COLUMNS || w.solids() != null || w.legacy()
                || ground && !slides(w, from)) {
            return false;
        }
        boxes.clear();
        int feet = PlayerPhysics.floor(y0);
        int by1 = PlayerPhysics.floor(y1);
        for (int bx = bx0; bx <= bx1; bx++) {
            for (int bz = bz0; bz <= bz1; bz++) {
                if (w.borderWall(bx, bz) != 0 || !w.columnLoaded(bx, bz) || w.columnDecidedBy(bx, bz) != 0L) {
                    return false;
                }
                // Fences and walls reach half a block into the cell above.
                for (int by = feet - 1; by <= by1; by++) {
                    int state = w.state(bx, by, bz);
                    if (state == 0) {
                        continue;
                    }
                    int id = state >>> 4;
                    if (state < 0 || state >>> 12 != 0 || id != WEB && BlockEffects.moves(w, state) || id == LILY_PAD) {
                        return false;
                    }
                    if (id == WEB || id == SOUL_SAND) {
                        meets(to, bx, by, bz, id == WEB);
                    }
                    BlockShapes.collect(w, bx, by, bz, x0 - NEAR, y0 + HAIR, z0 - NEAR, x1 + NEAR, y1, z1 + NEAR, boxes);
                }
            }
        }
        edge = ground && (from.y0 != from.y1 || !floorUnder(w, from.y0, x0 - AHEAD, x1 + AHEAD, z0 - AHEAD, z1 + AHEAD));
        return !boxes.uncertain() && !inside(from) && faces(to);
    }

    private void meets(OpenRange at, int bx, int by, int bz, boolean web) {
        // The cells from floor(min + 0.001) to floor(max - 0.001).
        if (!(at.x1 + R - INSIDE >= bx && at.x0 - R + INSIDE < bx + 1 && at.z1 + R - INSIDE >= bz
                && at.z0 - R + INSIDE < bz + 1 && at.y1 + PlayerPhysics.HEIGHT - INSIDE >= by
                && at.y0 + INSIDE < by + 1)) {
            return;
        }
        int sure = at.x0 + R - INSIDE - HAIR >= bx && at.x1 - R + INSIDE + HAIR < bx + 1
                && at.z0 + R - INSIDE - HAIR >= bz && at.z1 - R + INSIDE + HAIR < bz + 1
                && at.y0 + PlayerPhysics.HEIGHT - INSIDE - HAIR >= by && at.y1 + INSIDE + HAIR < by + 1 ? 1 : 0;
        if (web) {
            websMost++;
            websLeast += sure;
        } else {
            soulMost++;
            soulLeast += sure;
        }
    }

    /** A client put into a block is pushed out of it ({@code EntityPlayerSP.pushOutOfBlocks}): by 0.1 a tick. */
    private boolean inside(OpenRange from) {
        for (int i = 0; i < boxes.size(); i++) {
            if (boxes.maxX(i) > from.x0 - PUSHED && boxes.minX(i) < from.x1 + PUSHED && boxes.maxZ(i) > from.z0 - PUSHED
                    && boxes.minZ(i) < from.z1 + PUSHED && boxes.maxY(i) + SUNK > from.y0 + 0.5D
                    && boxes.minY(i) < from.y1 + PlayerPhysics.HEIGHT) {
                return true;
            }
        }
        return false;
    }

    /** Sets the faces, of blocks beside any height it had; false if two on a side may stop it. */
    private boolean faces(OpenRange to) {
        westFace = Double.NaN;
        eastFace = Double.NaN;
        northFace = Double.NaN;
        southFace = Double.NaN;
        for (int i = 0; i < boxes.size(); i++) {
            westFace = face(westFace, boxes.maxX(i) + R, to.x0, to.x1);
            eastFace = face(eastFace, boxes.minX(i) - R, to.x0, to.x1);
            northFace = face(northFace, boxes.maxZ(i) + R, to.z0, to.z1);
            southFace = face(southFace, boxes.minZ(i) - R, to.z0, to.z1);
            if (Double.isInfinite(westFace) || Double.isInfinite(eastFace) || Double.isInfinite(northFace)
                    || Double.isInfinite(southFace)) {
                return false;
            }
        }
        return true;
    }

    private static double face(double known, double at, double to0, double to1) {
        if (!(at >= to0 - 1.0E-6D && at <= to1 + 1.0E-6D) || Math.abs(known - at) < HAIR) {
            return known;
        }
        return Double.isNaN(known) ? at : Double.POSITIVE_INFINITY;
    }

    /** Full cubes everywhere in the layer under the feet: a sneak is not held at an edge here. */
    private static boolean floorUnder(BlockStates w, double y, double x0, double x1, double z0, double z1) {
        int by = PlayerPhysics.floor(y) - 1;
        for (int bx = PlayerPhysics.floor(x0); bx <= PlayerPhysics.floor(x1); bx++) {
            for (int bz = PlayerPhysics.floor(z0); bz <= PlayerPhysics.floor(z1); bz++) {
                int state = w.state(bx, by, bz);
                if (state < 0 || state >>> 12 != 0 || !BlockShapes.fullCube(state >>> 4, w.protocol())) {
                    return false;
                }
            }
        }
        return true;
    }

    /** One slipperiness under every place the tick may have begun. */
    private boolean slides(BlockStates w, OpenRange from) {
        slipperiness = 0.0F;
        for (int by = PlayerPhysics.floor(from.y0) - 1; by <= PlayerPhysics.floor(from.y1) - 1; by++) {
            for (int bx = PlayerPhysics.floor(from.x0); bx <= PlayerPhysics.floor(from.x1); bx++) {
                for (int bz = PlayerPhysics.floor(from.z0); bz <= PlayerPhysics.floor(from.z1); bz++) {
                    int state = w.state(bx, by, bz);
                    if (state < 0 || state >>> 12 != 0) {
                        return false;
                    }
                    float s = Materials.slipperiness(state >>> 4);
                    if (slipperiness != 0.0F && slipperiness != s) {
                        return false;
                    }
                    slipperiness = s;
                }
            }
        }
        return true;
    }
}
