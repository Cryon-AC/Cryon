package com.rajozost.anticheat.core.movement;

/**
 * The height of a client that leaves its positions out in the air, for {@link OpenJudge}. It does so while it is within
 * its threshold of the last one it sent, and gravity ends that within one to three ticks: whatever keys it holds,
 * wherever in the slack it is, and whatever wall it is against, since a block beside it only shortens a move. Where
 * nothing may have held it up, one that stays longer, or says afterwards that it did, stays there by itself.
 */
final class OpenHang {

    private static final double GRAVITY = 0.08D;
    private static final double DRAG = (double) 0.98F;
    /** A motion this small is taken as 0 (1.8, less from 1.9). */
    private static final double ZERO = 0.005D;
    /** The lowest a player's box gets (swimming): what is beside that is beside every pose. */
    private static final double BODY = 0.6D;
    /** More than any rounding, far less than a move. */
    private static final double FLUSH = 1.0E-7D;
    private static final double NEAR = 0.1D;
    private static final int MAX_COLUMNS = 16;
    private static final int MAX_HEIGHT = 8;

    private final BoxList boxes = new BoxList();
    /** The last sent position. */
    private boolean known;
    private double x;
    private double y;
    private double z;
    /** The last tick sent it. */
    private boolean sent;
    /** The highest the client may be, and the least and the most its last move may have risen; NaN: not known. */
    private double top;
    private double least = Double.NaN;
    private double most = Double.NaN;
    /** Where the client's box may be in the tick, sideways. */
    private double minX;
    private double maxX;
    private double minZ;
    private double maxZ;

    void forget() {
        known = false;
        least = Double.NaN;
        most = Double.NaN;
    }

    /**
     * How much higher the client is than gravity lets it be, 0 if it is not or the rule does not hold here. {@code
     * plain}: nothing but its keys, blocks and gravity moved it; {@code landed}: the engine has it on a floor; {@code
     * omit}: how far from the last sent position it may be without sending another; {@code inside}: {@link
     * PlayerBox#overlaps()} before the tick or after it.
     */
    double miss(BlockStates w, ClientTick t, boolean plain, boolean landed, double omit, double limit, int inside) {
        double miss = 0.0D;
        if (!plain || !known || t.back) {
            forget();
        } else if (sent && t.exact && t.ghosts == 0) {
            // OpenHeight's, which knows the motion.
            top = t.y;
            least = t.y - y;
            most = Double.NaN;
        } else {
            miss = left(w, t, landed, omit, limit, inside);
        }
        sent = t.exact;
        if (t.exact) {
            known = true;
            x = t.x;
            y = t.y;
            z = t.z;
        }
        return miss;
    }

    /** {@link #miss} for a tick that left its position out, or the first one after such. */
    private double left(BlockStates w, ClientTick t, boolean landed, double omit, double limit, int inside) {
        double before = sent ? 0.0D : omit;
        double after = t.exact ? 0.0D : omit;
        double height = t.exact ? t.y : y;
        double miss = 0.0D;
        double high = height + after;
        double rise = high - (y - before);
        if (t.ghosts > 0) {
            // Of several moves the last rises the least, but none says how many they were.
            rise = Math.max(rise, 0.0D);
        }
        boolean held = landed || Double.isNaN(least) || !OpenHeight.falls(w, t.protocol, x, y, z)
                || mayStand(w, t, omit, inside);
        if (!held && !Double.isNaN(most)) {
            double motion = (most - GRAVITY) * DRAG;
            if (Math.abs(motion) < ZERO + limit) {
                motion = Math.max(motion, 0.0D);
            }
            double off = height - after - (top + motion);
            if (t.ghosts > 0 && motion > 0.0D) {
                // It may have risen in every tick of them.
                off = 0.0D;
                rise = Math.min(rise, motion);
            } else if (off > limit) {
                miss = off;
            } else {
                high = Math.min(high, top + motion);
                rise = Math.min(rise, motion);
            }
        }
        top = high;
        most = held ? Double.NaN : rise;
        least = height - after - (y + before);
        return miss;
    }

    /**
     * Whether a floor may have been under the client before or after the tick, or something else near it may have held
     * it: a liquid, a cobweb, a ladder, a block it may see otherwise. {@code slack}: how far from the last sent position
     * it may have been.
     */
    private boolean mayStand(BlockStates w, ClientTick t, double slack, int inside) {
        // A wall the box is flush with is no floor; one it is an ulp in is.
        double flushX = (inside & 1) != 0 ? -FLUSH : FLUSH;
        double flushZ = (inside & 2) != 0 ? -FLUSH : FLUSH;
        minX = x - PlayerPhysics.HALF_WIDTH;
        maxX = x + PlayerPhysics.HALF_WIDTH;
        minZ = z - PlayerPhysics.HALF_WIDTH;
        maxZ = z + PlayerPhysics.HALF_WIDTH;
        if (!widen(w, slack, flushX, flushZ)) {
            return true;
        }
        double low = y;
        double high = y;
        if (t.exact) {
            minX = Math.min(minX, t.x - PlayerPhysics.HALF_WIDTH + flushX);
            maxX = Math.max(maxX, t.x + PlayerPhysics.HALF_WIDTH - flushX);
            minZ = Math.min(minZ, t.z - PlayerPhysics.HALF_WIDTH + flushZ);
            maxZ = Math.max(maxZ, t.z + PlayerPhysics.HALF_WIDTH - flushZ);
            low = Math.min(low, t.y);
            high = Math.max(high, t.y);
        }
        // A fall onto a floor while against a wall tries the step, which ends where the fall began, on the ground: the
        // floor may be as far down as the client wanted to fall.
        double fell = Math.min(least, t.ghosts > 0 ? -2.0D * slack : 0.0D);
        low = Math.min(low, y + (fell - GRAVITY) * DRAG) - slack - NEAR;
        high += slack + FLUSH;
        if (!gather(w, low, high, PlayerPhysics.HEIGHT, false)) {
            return true;
        }
        boxes.addMeeting(w.solids(), minX - NEAR, low, minZ - NEAR, maxX + NEAR, high + NEAR, maxZ + NEAR);
        return boxes.size() > 0;
    }

    /**
     * Makes the box as wide as the slack lets it go: to a side no further than the block beside it there. False if a
     * block is where the client is.
     */
    private boolean widen(BlockStates w, double slack, double flushX, double flushZ) {
        double left = slack;
        double right = slack;
        double back = slack;
        double front = slack;
        double bodyMinX = minX;
        double bodyMaxX = maxX;
        double bodyMinZ = minZ;
        double bodyMaxZ = maxZ;
        minX -= slack;
        maxX += slack;
        minZ -= slack;
        maxZ += slack;
        boolean clear = gather(w, y + slack, y - slack + BODY, 0.0D, true);
        minX = bodyMinX;
        maxX = bodyMaxX;
        minZ = bodyMinZ;
        maxZ = bodyMaxZ;
        if (!clear) {
            return false;
        }
        for (int i = 0; i < boxes.size(); i++) {
            // It stops the box from anywhere in the slack, not only at a corner the box may be past.
            boolean alongX = boxes.maxX(i) > minX + slack && boxes.minX(i) < maxX - slack;
            boolean alongZ = boxes.maxZ(i) > minZ + slack && boxes.minZ(i) < maxZ - slack;
            if (alongZ && boxes.minX(i) >= maxX - FLUSH) {
                right = Math.min(right, boxes.minX(i) - maxX - flushX);
            } else if (alongZ && boxes.maxX(i) <= minX + FLUSH) {
                left = Math.min(left, minX - boxes.maxX(i) - flushX);
            } else if (alongX && boxes.minZ(i) >= maxZ - FLUSH) {
                front = Math.min(front, boxes.minZ(i) - maxZ - flushZ);
            } else if (alongX && boxes.maxZ(i) <= minZ + FLUSH) {
                back = Math.min(back, minZ - boxes.maxZ(i) - flushZ);
            } else if (alongX || alongZ) {
                return false;
            }
        }
        minX -= left;
        maxX += right;
        minZ -= back;
        maxZ += front;
        return true;
    }

    /**
     * Takes the blocks' boxes that meet the box from {@code low} to {@code high}. False if one is not known, or if one
     * near it, up to {@code above} higher, may hold a player. {@code certain}: not a chest or anvil whose shape is not
     * known, which may stop no one there.
     */
    private boolean gather(BlockStates w, double low, double high, double above, boolean certain) {
        int x0 = PlayerPhysics.floor(minX - NEAR);
        int x1 = PlayerPhysics.floor(maxX + NEAR);
        int y0 = PlayerPhysics.floor(low) - 1;
        int y1 = PlayerPhysics.floor(high + above);
        int z0 = PlayerPhysics.floor(minZ - NEAR);
        int z1 = PlayerPhysics.floor(maxZ + NEAR);
        boxes.clear();
        if (x1 - x0 >= MAX_COLUMNS || z1 - z0 >= MAX_COLUMNS || (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_COLUMNS
                || y1 - y0 > MAX_HEIGHT) {
            return false;
        }
        for (int bx = x0; bx <= x1; bx++) {
            for (int bz = z0; bz <= z1; bz++) {
                if (w.borderWall(bx, bz) != 0) {
                    return false;
                }
                for (int by = y0; by <= y1; by++) {
                    int state = w.state(bx, by, bz);
                    if (state == 0) {
                        continue;
                    }
                    if (!BlockEffects.one(state) || BlockEffects.moves(w, state) && !BlockEffects.bounces(w, state)) {
                        return false;
                    }
                    if (certain && BlockShapes.anyBounds(w, state)) {
                        continue;
                    }
                    BlockShapes.collect(w, bx, by, bz, minX, low, minZ, maxX, high, maxZ, boxes);
                }
            }
        }
        return !boxes.uncertain();
    }
}
