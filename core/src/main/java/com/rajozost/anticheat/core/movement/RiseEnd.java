package com.rajozost.anticheat.core.movement;

/**
 * What may end a rise early, or lift the client besides its own motion, for {@link OpenHeight#cut}. A 1.8 client moves up
 * before it moves sideways, so only a block above its head stops it: a wall it stands or climbs beside does not.
 */
final class RiseEnd {

    /** Blocks this near the box may touch it. */
    private static final double NEAR = 0.1D;
    private static final double HAIR = 1.0E-7D;
    /** A face this near the box is one it touches. */
    private static final double FLUSH = 1.0E-9D;
    private static final int MAX_COLUMNS = 16;

    private final BoxList boxes = new BoxList();

    /**
     * Whether something may have changed a rise of {@code rise} from {@code x, y, z}, known to within {@code slack}
     * sideways. {@code inside}: {@link PlayerBox#overlaps()}. {@code ground}: it rises off a floor, which may bounce.
     */
    boolean near(BlockStates w, double x, double y, double z, double slack, double rise, int inside,
            boolean ground) {
        double reach = PlayerPhysics.HALF_WIDTH + NEAR;
        double top = y + PlayerPhysics.HEIGHT;
        int x0 = PlayerPhysics.floor(x - reach);
        int x1 = PlayerPhysics.floor(x + reach);
        int z0 = PlayerPhysics.floor(z - reach);
        int z1 = PlayerPhysics.floor(z + reach);
        int y0 = PlayerPhysics.floor(y) - 1;
        int y1 = PlayerPhysics.floor(top + rise);
        if (inside != 0 || !(rise < 4.0D) || (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_COLUMNS) {
            return true;
        }
        double side = PlayerPhysics.HALF_WIDTH + slack - FLUSH;
        int head = PlayerPhysics.floor(top - HAIR);
        int feet = PlayerPhysics.floor(y);
        boxes.clear();
        for (int bx = x0; bx <= x1; bx++) {
            for (int bz = z0; bz <= z1; bz++) {
                if (w.borderWall(bx, bz) != 0) {
                    return true;
                }
                // The client is not under a wall it has beside its head (a teleport may put it into one).
                boolean beside = apart(x, bx) || apart(z, bz);
                boolean wall = false;
                for (int by = y0; by <= y1; by++) {
                    int state = w.state(bx, by, bz);
                    if (state == 0) {
                        continue;
                    }
                    if (state < 0 || state >>> 12 != 0 || OpenHeight.moves(state >>> 4)
                            && (ground && by < feet || !OpenHeight.bounces(state >>> 4))) {
                        return true;
                    }
                    wall |= beside && by == head && BlockShapes.fullCube(state >>> 4, w.protocol());
                    if (!wall && by >= head - 1) {
                        BlockShapes.collect(w, bx, by, bz, x - side, top - HAIR, z - side, x + side, top + rise + HAIR,
                                z + side, boxes);
                    }
                }
                if (boxes.size() > 0 || boxes.uncertain()) {
                    return true;
                }
            }
        }
        boxes.addMeeting(w.solids(), x - reach, y - NEAR, z - reach, x + reach, top + rise + HAIR, z + reach);
        return boxes.size() > 0;
    }

    /** The box around {@code at} does not reach into the block at {@code cell}. */
    private static boolean apart(double at, int cell) {
        return at + PlayerPhysics.HALF_WIDTH <= cell + HAIR || at - PlayerPhysics.HALF_WIDTH >= cell + 1 - HAIR;
    }
}
