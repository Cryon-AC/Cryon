package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The height of a tick alone, for {@link MovementPredictor}. A client leaves out positions that moved less than its
 * threshold, so after standing still its start and its motion are only known to within a slack. The height does not need
 * the slack: with no block near the box, no velocity and no effect, the vertical motion depends neither on where in the
 * slack the client is nor on its keys. From the ground the first tick in the air is the full jump or one tick of gravity
 * (off an edge); after that each tick follows from the one before.
 */
final class OpenHeight {

    /** {@code EntityLivingBase}: the jump, the gravity and the drag, and the motion taken as 0 (1.8, from 1.9). */
    private static final double JUMP = (double) 0.42F;
    private static final double GRAVITY = 0.08D;
    private static final double DRAG = (double) 0.98F;
    private static final double ZERO = 0.005D;
    private static final double ZERO_MODERN = 0.003D;
    /** Blocks this near the box may touch it from a start the client left out. */
    private static final double NEAR = 0.1D;
    /** Ticks not judged after a pending velocity (it may be applied later than predicted). */
    static final int CALM_TICKS = 5;
    private static final double HAIR = 1.0E-7D;
    /** One tick's box touches at most this many columns and cells (a longer move is not judged here). */
    private static final int MAX_COLUMNS = 16;
    private static final int LILY_PAD = 111;
    /** The height of a lily pad up to 1.8. */
    private static final double PAD = 0.015625D;
    private static final int MAX_HEIGHT = 8;
    /** Blocks that change a player's vertical motion: liquids, cobweb, ladder, vine, slime, bed, pistons. */
    private static final boolean[] MOVES = new boolean[256];

    static {
        for (int id : new int[]{8, 9, 10, 11, 26, 29, 30, 33, 34, 36, 65, 106, 165}) {
            MOVES[id] = true;
        }
    }

    private final BoxList boxes = new BoxList();
    /** The last sent position, and whether the client was on the ground in every tick since. */
    private boolean known;
    private boolean ground;
    private double x;
    private double y;
    private double z;
    /** The sent position before that one. */
    private double beforeX;
    private double beforeZ;
    /** The height the tick's move began at: {@link #y}, or where the client was put back to; NaN if not known. */
    private double from = Double.NaN;
    /** The move up into the last tick, when it and the tick before it held positions; else NaN. */
    private double moved = Double.NaN;
    private boolean lastExact;
    /** Gravity made the motion after the last tick. */
    private boolean fell;
    /** Ticks left that are not judged. */
    private int wait = CALM_TICKS;

    /** Starts over: unknown state, a teleport, possible flight. */
    void forget() {
        known = false;
        moved = Double.NaN;
        lastExact = false;
        wait = CALM_TICKS;
    }

    /** Something else than the client's keys and gravity may have moved it: {@code ticks} are not judged from here. */
    void calm(int ticks) {
        wait = Math.max(wait, ticks);
    }

    /**
     * How far the tick's height is from the closest one a client in open air can reach, 0 if it is one of them (within
     * {@code limit}) or the rule does not hold here: a block, liquid, ladder, cobweb, slime, bed or piston near the
     * box, a velocity on its way, ticks the client may have left out, or a start whose height was not sent.
     */
    double miss(BlockStates w, MovementPredictor.Tick t, double limit) {
        from = y;
        double off = off(w, t, y, limit);
        if (t.back && known && !(Math.abs(off) <= limit)) {
            // Its own block, refused by the server, may have put it back to there first; its motion goes on.
            double back = t.ghosts > 0 || !lastExact ? Double.NaN : off(w, t, t.backY, limit);
            from = Math.abs(back) <= limit ? t.backY : Double.NaN;
            off = Math.abs(back) > limit ? closer(off, back) : 0.0D;
        }
        if (!t.exact || t.onGround || !known || !fell || wait > 0 || Protocols.legacy(t.protocol)) {
            return 0.0D;
        }
        if (!(Math.abs(off) > limit)) {
            return 0.0D;
        }
        // Knocked up, faster than a jump: a ceiling may be that far away.
        double rise = Math.max(Math.max(jump(t.jumpBoost), 0.0D), ground ? 0.0D : (moved - GRAVITY) * DRAG);
        if (ground && t.effectAlt) {
            rise = Math.max(rise, jump(t.altJumpBoost));
        }
        return open(t, w, Math.max(t.y, y + rise)) ? off : 0.0D;
    }

    /** {@link #miss} for a move from height {@code start}, whatever is around the player; NaN if not known. */
    private double off(BlockStates w, MovementPredictor.Tick t, double start, double limit) {
        double dy = t.y - start;
        double jump = jump(t.jumpBoost);
        if (ground) {
            if (dy == 0.0D) {
                return 0.0D;
            }
            double off = closer(dy - jump, dy + GRAVITY * DRAG);
            if (t.effectAlt) {
                off = closer(off, dy - jump(t.altJumpBoost));
            }
            if (!lastExact && Math.abs(off) > limit && besidePad(w, t)) {
                // Walked off a lily pad or onto one, with a position too near the last one to be sent.
                off = closer(off, closer(off - PAD, off + PAD));
            }
            return off;
        }
        if (t.ghosts > 0) {
            return Double.NaN;
        }
        double motion = (moved - GRAVITY) * DRAG;
        if (Math.abs(motion) < (Protocols.newerThan18(t.protocol) ? ZERO_MODERN : ZERO) + limit) {
            // Taken as 0, or on the edge of it: both.
            return closer(dy, dy - motion);
        }
        return dy - motion;
    }

    /** 1.8: a lily pad under the box or beside it, the only block whose top is within the threshold of another's. */
    private boolean besidePad(BlockStates w, MovementPredictor.Tick t) {
        if (Protocols.newerThan18(t.protocol)) {
            return false;
        }
        int by = PlayerPhysics.floor(y);
        double reach = PlayerPhysics.HALF_WIDTH + NEAR;
        for (int bx = PlayerPhysics.floor(x - reach); bx <= PlayerPhysics.floor(x + reach); bx++) {
            for (int bz = PlayerPhysics.floor(z - reach); bz <= PlayerPhysics.floor(z + reach); bz++) {
                int state = w.state(bx, by, bz);
                if (state < 0 || state >>> 12 != 0 || state >>> 4 == LILY_PAD) {
                    return true;
                }
            }
        }
        return false;
    }

    /** After every tick {@link #miss} was asked about. */
    void next(BlockStates w, MovementPredictor.Tick t) {
        wait = Math.max(0, wait - 1);
        if (t.exact) {
            // Ticks left out on the way (the top of a jump): the move is more than one tick's.
            moved = lastExact && t.ghosts == 0 ? t.y - from : Double.NaN;
            beforeX = known ? x : t.x;
            beforeZ = known ? z : t.z;
            known = true;
            x = t.x;
            y = t.y;
            z = t.z;
            ground = t.onGround;
        } else {
            moved = Double.NaN;
            // A landing without its position (less than the threshold): the height is not known to the last digit. Nor
            // after a step that ended above the floor (up to 1.13.2: onto a carpet in a fall), which it then sinks to.
            ground &= t.onGround;
            known &= !lastExact || !ground || onFloor(w);
        }
        lastExact = t.exact;
        // With the blocks of this tick: a chunk that comes before the next one does not change the motion it made.
        fell = known && falls(w, t.protocol, x, y, z);
    }

    /** The top of a block is right under the feet at the last sent position. */
    private boolean onFloor(BlockStates w) {
        double minX = x - PlayerPhysics.HALF_WIDTH;
        double maxX = x + PlayerPhysics.HALF_WIDTH;
        double minZ = z - PlayerPhysics.HALF_WIDTH;
        double maxZ = z + PlayerPhysics.HALF_WIDTH;
        int y1 = PlayerPhysics.floor(y);
        boxes.clear();
        for (int bx = PlayerPhysics.floor(minX); bx <= PlayerPhysics.floor(maxX); bx++) {
            for (int bz = PlayerPhysics.floor(minZ); bz <= PlayerPhysics.floor(maxZ); bz++) {
                // Fences and walls reach half a block into the cell above.
                for (int by = PlayerPhysics.floor(y - HAIR) - 1; by <= y1; by++) {
                    int state = w.state(bx, by, bz);
                    if (state != 0) {
                        BlockShapes.collect(w, bx, by, bz, minX, y - HAIR, minZ, maxX, y, maxZ, boxes);
                    }
                }
            }
        }
        return boxes.size() > 0;
    }

    /**
     * True if gravity made the motion after a tick that ended here: in a column the client does not have, or may not
     * have, it sinks at 0.1 instead (before 1.16.4, {@link PlayerPhysics}).
     */
    private static boolean falls(BlockStates w, int protocol, double x, double y, double z) {
        return protocol >= Protocols.V1_16_4 || w.columnLoaded((int) x, (int) z)
                && w.state((int) x, PlayerPhysics.floor(y), (int) z) != BlockStates.UNKNOWN;
    }

    private static double jump(int boost) {
        return JUMP + (double) (0.1F * (float) boost);
    }

    private static double closer(double a, double b) {
        return Math.abs(a) <= Math.abs(b) ? a : b;
    }

    /**
     * No block, liquid or effect near the box on its way from the last sent position to this one, up to feet at
     * {@code highest}; nothing below that bounces or moves the player. In the air also on the way to the last one,
     * and just below it: a ceiling, or a slab the jump stepped onto, ended the rise this tick is computed from.
     */
    private boolean open(MovementPredictor.Tick t, BlockStates w, double highest) {
        double minX = Math.min(Math.min(x, beforeX), t.x) - PlayerPhysics.HALF_WIDTH - NEAR;
        double maxX = Math.max(Math.max(x, beforeX), t.x) + PlayerPhysics.HALF_WIDTH + NEAR;
        double minZ = Math.min(Math.min(z, beforeZ), t.z) - PlayerPhysics.HALF_WIDTH - NEAR;
        double maxZ = Math.max(Math.max(z, beforeZ), t.z) + PlayerPhysics.HALF_WIDTH + NEAR;
        double minY = ground ? y + HAIR : y - NEAR;
        double maxY = highest + PlayerPhysics.HEIGHT;
        int x0 = PlayerPhysics.floor(minX);
        int x1 = PlayerPhysics.floor(maxX);
        int y0 = PlayerPhysics.floor(Math.min(y, t.y) - GRAVITY) - 1;
        int y1 = PlayerPhysics.floor(maxY);
        int z0 = PlayerPhysics.floor(minZ);
        int z1 = PlayerPhysics.floor(maxZ);
        if (x1 - x0 >= MAX_COLUMNS || z1 - z0 >= MAX_COLUMNS || (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_COLUMNS
                || y1 - y0 > MAX_HEIGHT) {
            return false;
        }
        boxes.clear();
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
                    // Also a block the client may not have (its own dig, a change on its way).
                    if (state < 0 || state >>> 12 != 0 || MOVES[state >>> 4]) {
                        return false;
                    }
                    BlockShapes.collect(w, bx, by, bz, minX, minY, minZ, maxX, maxY, maxZ, boxes);
                    if (boxes.size() > 0 || boxes.uncertain()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
