package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The height of a tick alone, for {@link MovementPredictor}. A client leaves out positions that moved less than its
 * threshold, so after standing still its start and its motion are only known to within a slack. The height does not need
 * the slack: with no block near the box, no velocity and no effect, the vertical motion depends neither on where in the
 * slack the client is nor on its keys. From the ground the first tick in the air is the full jump or one tick of gravity
 * (off an edge); after that each tick follows from the one before. Next to blocks only the most it can rise is known.
 */
final class OpenHeight {

    /** {@code EntityLivingBase}: the jump, the gravity and the drag, and the motion taken as 0 (1.8, from 1.9). */
    private static final double JUMP = (double) 0.42F;
    private static final double GRAVITY = 0.08D;
    private static final double DRAG = (double) 0.98F;
    private static final double ZERO = 0.005D;
    private static final double ZERO_MODERN = 0.003D;
    /** The most a ladder or vine lifts: 0.2 after a move that hit a wall, then gravity and drag. */
    private static final double CLIMB = (0.2D - GRAVITY) * DRAG;
    /** Blocks this near the box may touch it from a start the client left out. */
    private static final double NEAR = 0.1D;
    /** Ticks not judged after a pending velocity (it may be applied later than predicted). */
    static final int CALM_TICKS = 5;
    private static final double HAIR = 1.0E-7D;
    /** How far into a block's side the box may reach by rounding alone. */
    private static final double FLUSH = 1.0E-9D;
    /** One tick's box touches at most this many columns and cells (a longer move is not judged here). */
    private static final int MAX_COLUMNS = 16;
    private static final int BED = 26;
    private static final int LILY_PAD = 111;
    private static final int SLIME = 165;
    /** The height of a lily pad up to 1.8. */
    private static final double PAD = 0.015625D;
    private static final int MAX_HEIGHT = 8;
    /** Blocks that change a player's vertical motion: liquids, cobweb, ladder, vine, slime, bed, pistons. */
    static final boolean[] MOVES = new boolean[256];

    static {
        for (int id : new int[]{8, 9, 10, 11, BED, 29, 30, 33, 34, 36, 65, 106, SLIME}) {
            MOVES[id] = true;
        }
    }

    private final BoxList boxes = new BoxList();
    private final RiseEnd above = new RiseEnd();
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
    /** The one before {@link #moved}. */
    private double movedBefore = Double.NaN;
    private boolean lastExact;
    /** A floor held the client in the last tick, in the world as it was then: it may be gone in the next one. */
    private boolean stood;
    /** What the last tick met leaves its mark on the next one, even if it is gone by then: a cobweb, slime, a liquid. */
    private boolean marked;
    /** The same for a ladder or vine, which lifts by {@link #CLIMB} at most. */
    private boolean lifted;
    /** {@link #supported}: a ladder or vine is near the box. */
    private boolean ladderNear;
    /** Gravity made the motion after the last tick. */
    private boolean fell;
    /** The last move was not gravity's, and a block near it may be why (a ceiling), which can be gone by the next tick. */
    private boolean bent;
    /** The last height was the one its keys and gravity gave, so its move shows the motion; and the one before that. */
    private boolean free;
    private boolean afterFree;
    /** Ticks left that are not judged. */
    private int wait = CALM_TICKS;

    /** Starts over: unknown state, a teleport, possible flight. */
    void forget() {
        known = false;
        moved = Double.NaN;
        lastExact = false;
        bent = false;
        free = false;
        wait = CALM_TICKS;
    }

    /** Something else than the client's keys and gravity may have moved it: {@code ticks} are not judged from here. */
    void calm(int ticks) {
        wait = Math.max(wait, ticks);
    }

    /** Something else than its keys and gravity may move it in this tick. */
    boolean waits() {
        return wait > 0;
    }

    /**
     * How far the tick's height is from the closest one a client in open air can reach, 0 if it is one of them (within
     * {@code limit}) or the rule does not hold here: a block, liquid, ladder, cobweb, slime, bed or piston near the
     * box, a velocity on its way, ticks the client may have left out, or a start whose height was not sent.
     */
    double miss(BlockStates w, ClientTick t, double limit) {
        from = y;
        double off = off(w, t, y, limit);
        if (t.back && known && !(Math.abs(off) <= limit)) {
            // Its own block, refused by the server, may have put it back to there first; its motion goes on.
            double back = t.ghosts > 0 || !lastExact ? Double.NaN : off(w, t, t.backY, limit);
            from = Math.abs(back) <= limit ? t.backY : Double.NaN;
            off = Math.abs(back) > limit ? closer(off, back) : 0.0D;
        }
        afterFree = free;
        free = Math.abs(off) <= limit;
        boolean fromBent = bent && !ground;
        // 1.9+, also one whose height was not known (the second of a jump out of a rest): what bent it may be gone too.
        bent = Math.abs(off) > limit || Double.isNaN(off) && Protocols.newerThan18(t.protocol);
        if (!bent || !t.exact || t.onGround || !known || !fell || marked || lifted || wait > 0) {
            return 0.0D;
        }
        // Knocked up, faster than a jump: a ceiling may be that far away.
        double rise = Math.max(Math.max(jump(t.jumpBoost), 0.0D),
                ground || Double.isNaN(moved) ? 0.0D : (moved - GRAVITY) * DRAG);
        if (ground && t.effectAlt) {
            rise = Math.max(rise, jump(t.altJumpBoost));
        }
        bent = !open(t, w, Math.max(t.y, y + rise));
        return bent || fromBent || Double.isNaN(off) ? 0.0D : off;
    }

    /** {@link #miss} for a move from height {@code start}, whatever is around the player; NaN if not known. */
    private double off(BlockStates w, ClientTick t, double start, double limit) {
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
    private boolean besidePad(BlockStates w, ClientTick t) {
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

    /**
     * How much higher than gravity lets it the client went in the air next to blocks (a wall climbed, a slow fall along
     * one), 0 if it did not or the rule does not hold here. Neither its keys nor where in the slack it is matter: a
     * block only ever shortens a move, except by a step up, and a step or a jump takes a floor within the tick's fall.
     * On a ladder or vine the wall may have lifted it as well, whichever keys it held: by {@link #CLIMB}.
     * {@code inside}: {@link PlayerBox#overlaps()} before the tick or after it.
     */
    double climbed(BlockStates w, ClientTick t, double limit, int inside) {
        if (!t.exact || !known || !fell || stood || marked || wait > 0 || t.ghosts > 0 || Double.isNaN(moved)
                || mayHaveLanded(t) && Double.isNaN(movedBefore)) {
            return 0.0D;
        }
        double motion = (moved - GRAVITY) * DRAG;
        // The motion the last move had, if nothing stopped it, or less; so small that it may be taken as 0: that.
        boolean zero = Math.abs(motion) < (Protocols.newerThan18(t.protocol) ? ZERO_MODERN : ZERO) + limit;
        double rise = t.y - from;
        double off = rise - (zero ? Math.max(motion, 0.0D) : motion);
        if (!(off > limit) || supported(w, t, motion, inside)) {
            return 0.0D;
        }
        if (ladderNear || lifted) {
            off = Math.min(off, rise - CLIMB);
        }
        return off > limit ? off : 0.0D;
    }

    /**
     * How far off a rise is whose height is known although a wall is beside it, 0 if it is right or the rule does not hold
     * here (1.8 and older): the jump off a floor, and the tick after any rise. Less is a rise cut short with no ceiling
     * there (a wall climbed at a speed of its own), more off the floor a higher jump. {@code inside}: as {@link #climbed}.
     */
    double cut(BlockStates w, ClientTick t, double limit, int inside) {
        if (!t.exact || t.onGround || t.back || !known || !fell || marked || lifted || wait > 0 || t.ghosts > 0
                || Protocols.newerThan18(t.protocol)) {
            return 0.0D;
        }
        double rise = t.y - from;
        double motion = ground ? jump(t.jumpBoost) : (moved - GRAVITY) * DRAG;
        double off = rise - motion;
        if (ground) {
            if (t.effectAlt) {
                off = closer(off, rise - jump(t.altJumpBoost));
                motion = Math.max(motion, jump(t.altJumpBoost));
            }
            if (!(rise > limit)) {
                return 0.0D;
            }
        } else if (stood || !afterFree || !(motion > ZERO + limit) || off > 0.0D) {
            return 0.0D;
        }
        if (!(Math.abs(off) > limit) || ground && (onTop(t.y) || onBoat(w, t) || !lastExact && besidePad(w, t))) {
            return 0.0D;
        }
        double slack = lastExact ? 0.0D : Protocols.movementThreshold(t.protocol);
        return above.near(w, x, y, z, slack, Math.max(rise, motion), inside, ground) ? 0.0D : off;
    }

    /** A height a block's top may have (1.8: sixteenths, a lily pad's a quarter of one): a jump may have stepped there. */
    private static boolean onTop(double height) {
        double parts = height * 64.0D;
        return Math.abs(parts - Math.rint(parts)) < 1.0E-5D;
    }

    /** A boat is near the move, onto whose top a jump may have stepped up. */
    private boolean onBoat(BlockStates w, ClientTick t) {
        if (w.solids() == null) {
            return false;
        }
        double reach = PlayerPhysics.HALF_WIDTH + NEAR;
        boxes.clear();
        boxes.addMeeting(w.solids(), Math.min(x, t.x) - reach, y - NEAR, Math.min(z, t.z) - reach,
                Math.max(x, t.x) + reach, t.y + NEAR, Math.max(z, t.z) + reach);
        return boxes.size() > 0;
    }

    /** 1.8: a tick that landed or stepped up says so; after it, whether the last one did is told by its on-ground. */
    private boolean mayHaveLanded(ClientTick t) {
        return ground || Protocols.newerThan18(t.protocol);
    }

    /** A jump off a floor the client stood on, so of one tick, however many positions it left out before. */
    private boolean leapt(ClientTick t) {
        if (!ground || t.onGround || wait > 0 || t.ghosts > 0 || Protocols.newerThan18(t.protocol)) {
            return false;
        }
        double rise = t.y - from;
        return Math.abs(rise - jump(t.jumpBoost)) <= Margins.LANDED
                || t.effectAlt && Math.abs(rise - jump(t.altJumpBoost)) <= Margins.LANDED;
    }

    /**
     * After every tick {@link #miss} was asked about. {@code landed}: its move, as predicted, ended on a floor;
     * {@code marked}: it met something that changes the height of the next one; {@code lifted}: a ladder or vine.
     */
    void next(BlockStates w, ClientTick t, boolean landed, boolean marked, boolean lifted) {
        boolean leapt = t.exact && leapt(t);
        wait = Math.max(0, wait - 1);
        if (t.exact) {
            // Ticks left out on the way (the top of a jump): the move is more than one tick's.
            movedBefore = moved;
            moved = leapt || lastExact && t.ghosts == 0 ? t.y - from : Double.NaN;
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
            known &= !lastExact || !ground || onFloor(w, x, z);
        }
        lastExact = t.exact;
        // With the blocks of this tick: a chunk that comes before the next one does not change the motion it made.
        fell = known && falls(w, t.protocol, x, y, z);
        this.marked = marked;
        this.lifted = lifted;
        // The tick moved down first, then sideways: the floor under where it began held it too.
        stood = landed || known && t.onGround && (onFloor(w, x, z) || boxes.uncertain()
                || t.exact && (onFloor(w, beforeX, beforeZ) || boxes.uncertain()));
    }

    /** The top of a block is right under the feet at the last sent height, there. */
    private boolean onFloor(BlockStates w, double x, double z) {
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
        boxes.addMeeting(w.solids(), minX, y - HAIR, minZ, maxX, y, maxZ);
        return boxes.size() > 0;
    }

    /**
     * True if gravity made the motion after a tick that ended here: in a column the client does not have, or may not
     * have, it sinks at 0.1 instead (before 1.16.4, {@link PlayerPhysics}).
     */
    static boolean falls(BlockStates w, int protocol, double x, double y, double z) {
        return protocol >= Protocols.V1_16_4 || w.columnLoaded((int) x, (int) z)
                && w.columnDecidedBy((int) x, (int) z) == 0L
                && w.there().state((int) x, PlayerPhysics.floor(y), (int) z) != BlockStates.UNKNOWN;
    }

    private static double jump(int boost) {
        return JUMP + (double) (0.1F * (float) boost);
    }

    private static double closer(double a, double b) {
        return Math.abs(a) <= Math.abs(b) ? a : b;
    }

    /**
     * Whether a floor may have been under the client before or after this tick, or something else near the box may
     * have lifted it: a liquid, slime, a piston, a block it may see otherwise. A ladder or vine: {@link #ladderNear}.
     */
    private boolean supported(BlockStates w, ClientTick t, double motion, int inside) {
        ladderNear = false;
        // A tick moves down first, then sideways: it may end on the ground beside the block it stood on.
        double minX = Math.min(Math.min(x, beforeX), t.x) - PlayerPhysics.HALF_WIDTH;
        double maxX = Math.max(Math.max(x, beforeX), t.x) + PlayerPhysics.HALF_WIDTH;
        double minZ = Math.min(Math.min(z, beforeZ), t.z) - PlayerPhysics.HALF_WIDTH;
        double maxZ = Math.max(Math.max(z, beforeZ), t.z) + PlayerPhysics.HALF_WIDTH;
        // A fall onto a floor while against a wall tries the step (0.6 up, sideways, 0.6 down), which ends where the fall
        // began, on the ground: the last tick may have landed on a floor as far down as it wanted to fall.
        double low = Math.min(Math.min(t.y, y + motion), y) - NEAR;
        if (mayHaveLanded(t)) {
            low = Math.min(low, y - moved + Math.min(0.0D, (movedBefore - GRAVITY) * DRAG) - NEAR);
        }
        int x0 = PlayerPhysics.floor(minX - NEAR);
        int x1 = PlayerPhysics.floor(maxX + NEAR);
        int y0 = PlayerPhysics.floor(low) - 1;
        int y1 = PlayerPhysics.floor(Math.max(Math.max(y, t.y), y - moved) + PlayerPhysics.HEIGHT);
        int z0 = PlayerPhysics.floor(minZ - NEAR);
        int z1 = PlayerPhysics.floor(maxZ + NEAR);
        if (x1 - x0 >= MAX_COLUMNS || z1 - z0 >= MAX_COLUMNS || (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_COLUMNS
                || y1 - y0 > MAX_HEIGHT) {
            return true;
        }
        // A wall the box is flush with is no floor; one it is an ulp in is, as before it moved along the axis.
        double flushX = (inside & 1) != 0 ? -FLUSH : FLUSH;
        double flushZ = (inside & 2) != 0 ? -FLUSH : FLUSH;
        boxes.clear();
        for (int bx = x0; bx <= x1; bx++) {
            for (int bz = z0; bz <= z1; bz++) {
                if (w.borderWall(bx, bz) != 0) {
                    return true;
                }
                for (int by = y0; by <= y1; by++) {
                    int state = w.state(bx, by, bz);
                    if (state == 0) {
                        continue;
                    }
                    if (!BlockEffects.one(state)) {
                        return true;
                    }
                    if (BlockEffects.climbable(w, state) && !BlockEffects.liquid(w, state)) {
                        ladderNear = true;
                    } else if (BlockEffects.moves(w, state) && !BlockEffects.bounces(w, state)) {
                        return true;
                    }
                    // Slime and beds only throw up what falls onto them: a wall of them is one like any other.
                    BlockShapes.collect(w, bx, by, bz, minX + flushX, low, minZ + flushZ, maxX - flushX, y + HAIR,
                            maxZ - flushZ, boxes);
                    if (boxes.size() > 0 || boxes.uncertain()) {
                        return true;
                    }
                }
            }
        }
        boxes.addMeeting(w.solids(), minX + flushX, low, minZ + flushZ, maxX - flushX, y + HAIR, maxZ - flushZ);
        return boxes.size() > 0;
    }

    /**
     * No block, liquid or effect near the box on its way from the last sent position to this one, up to feet at
     * {@code highest}; nothing below that bounces or moves the player. In the air also on the way to the last one,
     * and just below it: a ceiling, or a slab the jump stepped onto, ended the rise this tick is computed from.
     */
    private boolean open(ClientTick t, BlockStates w, double highest) {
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
                    if (!BlockEffects.one(state) || BlockEffects.moves(w, state)) {
                        return false;
                    }
                    BlockShapes.collect(w, bx, by, bz, minX, minY, minZ, maxX, maxY, maxZ, boxes);
                    if (boxes.size() > 0 || boxes.uncertain()) {
                        return false;
                    }
                }
            }
        }
        boxes.addMeeting(w.solids(), minX, minY, minZ, maxX, maxY, maxZ);
        return boxes.size() == 0;
    }
}
