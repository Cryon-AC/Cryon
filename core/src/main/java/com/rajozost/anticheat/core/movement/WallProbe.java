package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** Questions about the walls, the ceiling and the open space around the player that play no tick. */
final class WallProbe {

    private final PlayerPhysics p;
    private final BoxClip clip;
    private final PlayerBox box;

    static final int FACE_X = 1;
    static final int FACE_Z = 2;
    static final int FACE_FEET = 4;
    static final int FACE_HEAD = 8;
    static final int ALL_FACES = 15;

    /**
     * {@link #sweepFree}: taken off the swept box's top and bottom so a floor or ceiling it rests on does not count.
     */
    private static final double SWEEP_HAIR = 1.0E-7D;
    /**
     * {@link #sweepFree}, {@link #ceilingEdge}: the longest way looked at (a knockback moves at most 3.9 blocks). The
     * client chooses where the way ends: one thousands of blocks away would read millions of blocks on the main thread.
     */
    private static final double SWEEP_MAX = 16.0D;

    WallProbe(PlayerPhysics p, BoxClip clip, PlayerBox box) {
        this.p = p;
        this.clip = clip;
        this.box = box;
    }

    /**
     * True if a collision box starts right above the head (within {@link PlayerBox#TOUCH}): flying against it, inputs
     * that push up and inputs that do not end in the same place, with different vertical motions.
     */
    public boolean touchesCeiling(BlockStates w) {
        box.build();
        clip.collide(w, box.minX, box.maxY, box.minZ, box.maxX, box.maxY + PlayerBox.TOUCH, box.maxZ);
        return clip.boxes.size() > 0;
    }

    /**
     * The axes along which the motion points into a wall the body touches (within {@link PlayerBox#TOUCH}): bit 0 x,
     * bit 1 z. A move the wall stopped there would have left none.
     */
    int wallsAhead(BlockStates w) {
        return wallsAhead(w, p);
    }

    /** {@link #wallsAhead(BlockStates)}, also a wall the body touched on its way {@code from} there. */
    int wallsAhead(BlockStates w, PlayerPhysics from) {
        boolean before = p.uncertain;
        box.build();
        double backX = from.x - p.x;
        double backY = from.y - p.y;
        double backZ = from.z - p.z;
        double minX = box.minX + Math.min(0.0D, backX) + PlayerBox.TOUCH;
        double minY = box.minY + Math.min(0.0D, backY) + PlayerBox.TOUCH;
        double minZ = box.minZ + Math.min(0.0D, backZ) + PlayerBox.TOUCH;
        double maxX = box.maxX + Math.max(0.0D, backX) - PlayerBox.TOUCH;
        double maxY = box.maxY + Math.max(0.0D, backY) - PlayerBox.TOUCH;
        double maxZ = box.maxZ + Math.max(0.0D, backZ) - PlayerBox.TOUCH;
        int ahead = 0;
        if (p.motionX != 0.0D) {
            clip.collide(w, p.motionX > 0.0D ? box.maxX : box.minX - PlayerBox.TOUCH, minY, minZ,
                    p.motionX > 0.0D ? box.maxX + PlayerBox.TOUCH : box.minX, maxY, maxZ);
            ahead = clip.boxes.size() > 0 ? 1 : 0;
        }
        if (p.motionZ != 0.0D) {
            clip.collide(w, minX, minY, p.motionZ > 0.0D ? box.maxZ : box.minZ - PlayerBox.TOUCH, maxX, maxY,
                    p.motionZ > 0.0D ? box.maxZ + PlayerBox.TOUCH : box.minZ);
            ahead |= clip.boxes.size() > 0 ? 2 : 0;
        }
        p.uncertain = before;
        return ahead;
    }

    /**
     * Where a block, whatever it is, could have stopped the client at this position: the sides of its box, its feet and
     * its head that are on the grid of 1/16 every block's faces lie on; the top of a lily pad is on one of 1/64.
     */
    int faces(double x, double y, double z) {
        int faces = face(x - PlayerPhysics.HALF_WIDTH) || face(x + PlayerPhysics.HALF_WIDTH) ? FACE_X : 0;
        faces |= face(z - PlayerPhysics.HALF_WIDTH) || face(z + PlayerPhysics.HALF_WIDTH) ? FACE_Z : 0;
        faces |= face(4.0D * y) ? FACE_FEET : 0;
        return faces | (face(y + PlayerPhysics.HEIGHT)
                || p.protocol >= Protocols.V1_9 && (face(y + (double) 1.65F) || face(y + (double) 1.5F)) ? FACE_HEAD
                        : 0);
    }

    /** On the grid, within what 1.13+ clips to. */
    private static boolean face(double v) {
        return Math.abs(v * 16.0D - Math.rint(v * 16.0D)) <= 1.0E-5D;
    }

    /**
     * The axes ({@link #FACE_X}, {@link #FACE_Z}) along which this move, from {@code fromX}, {@code fromZ}, reached a
     * wall with its last {@link PlayerBox#TOUCH}: whether it was stopped there (and lifted, on a ladder) or just ended
     * there was decided by the client's own box, an ulp from the one built from its position. Also a move of less than
     * that from the wall itself: the sine table's 90 degrees leave 1E-18 on the other axis. Up to 1.12 (1.13+ clips
     * within 1E-7).
     */
    int grazes(BlockStates w, double fromX, double fromZ) {
        int full = p.wantedX != 0.0D && Math.abs(p.x - fromX - p.wantedX) <= PlayerBox.TOUCH ? FACE_X : 0;
        full |= p.wantedZ != 0.0D && Math.abs(p.z - fromZ - p.wantedZ) <= PlayerBox.TOUCH ? FACE_Z : 0;
        if (full == 0 || p.protocol >= Protocols.V1_13) {
            return 0;
        }
        int hit = p.collidedHorizontally ? (p.motionX == 0.0D ? FACE_X : 0) | (p.motionZ == 0.0D ? FACE_Z : 0) : 0;
        return full & (hit | wallsAhead(w));
    }

    /**
     * Whether a side of the body touches a block (within {@link PlayerBox#TOUCH}): a push that way ends the move
     * against it.
     */
    boolean touchesWall(BlockStates w) {
        boolean before = p.uncertain;
        box.build();
        clip.collide(w, box.minX - PlayerBox.TOUCH, box.minY + PlayerBox.TOUCH, box.minZ + PlayerBox.TOUCH, box.maxX
                + PlayerBox.TOUCH, box.maxY - PlayerBox.TOUCH, box.maxZ - PlayerBox.TOUCH);
        boolean touches = clip.boxes.size() > 0;
        if (!touches) {
            clip.collide(w, box.minX + PlayerBox.TOUCH, box.minY + PlayerBox.TOUCH, box.minZ - PlayerBox.TOUCH, box.maxX
                    - PlayerBox.TOUCH, box.maxY - PlayerBox.TOUCH, box.maxZ + PlayerBox.TOUCH);
            touches = clip.boxes.size() > 0;
        }
        p.uncertain = before;
        return touches;
    }

    /**
     * True if a move from {@code from} to this position may have met a wall: at its end, or between its two sideways
     * axes, after which the second one can leave the wall behind.
     */
    boolean touchedWall(BlockStates w, PlayerPhysics from) {
        if (touchesWall(w)) {
            return true;
        }
        double ownX = p.x;
        double ownZ = p.z;
        p.z = from.z;
        boolean touched = touchesWall(w);
        if (!touched && Protocols.newerThan18(w.protocol())) {
            // 1.8.9 always moves along x first.
            p.x = from.x;
            p.z = ownZ;
            touched = touchesWall(w);
        }
        p.x = ownX;
        p.z = ownZ;
        box.build();
        return touched;
    }

    /**
     * Whether the headroom of a rise of {@code rise} depends on where within {@code margin} of this position the player
     * stands: a ceiling's edge lies inside the margin. A side where a block closes the body in does not count (what is
     * over that block is a wall going on, no ceiling). Looks at most {@link #SWEEP_MAX} up. Does not change this
     * object's state but its scratch list.
     */
    public boolean ceilingEdge(BlockStates w, double wanted, double margin) {
        boolean before = p.uncertain;
        double rise = Math.min(wanted, SWEEP_MAX);
        box.build();
        double minX = clip.empty(w, box.minX - margin, box.minY, box.minZ, box.minX, box.maxY, box.maxZ) ? box.minX
                - margin : box.minX;
        double maxX = clip.empty(w, box.maxX, box.minY, box.minZ, box.maxX + margin, box.maxY, box.maxZ) ? box.maxX
                + margin : box.maxX;
        double minZ = clip.empty(w, box.minX, box.minY, box.minZ - margin, box.maxX, box.maxY, box.minZ) ? box.minZ
                - margin : box.minZ;
        double maxZ = clip.empty(w, box.minX, box.minY, box.maxZ, box.maxX, box.maxY, box.maxZ + margin) ? box.maxZ
                + margin : box.maxZ;
        boolean edge = headroom(w, minX, minZ, maxX, maxZ, rise)
                < headroom(w, box.minX + margin, box.minZ + margin, box.maxX - margin, box.maxZ - margin, rise);
        p.uncertain = before;
        return edge;
    }

    /**
     * The lowest bottom of a block over the head of {@link PlayerBox#build}, at most {@code rise} up, over the given
     * ground.
     */
    private double headroom(BlockStates w, double minX, double minZ, double maxX, double maxZ, double rise) {
        clip.collide(w, minX, box.maxY, minZ, maxX, box.maxY + rise, maxZ);
        double lowest = box.maxY + rise;
        for (int i = 0; i < clip.boxes.size(); i++) {
            if (clip.boxes.minY(i) >= box.maxY - PlayerBox.TOUCH) {
                lowest = Math.min(lowest, clip.boxes.minY(i));
            }
        }
        return lowest;
    }

    /** Only the position, {@code (dx, dz)} on: up to the first wall on the way, along x and z each. */
    public void slide(BlockStates w, double dx, double dz) {
        clip.collideAll(w, p.x - PlayerPhysics.HALF_WIDTH, p.y + SWEEP_HAIR, p.z - PlayerPhysics.HALF_WIDTH, p.x
                + PlayerPhysics.HALF_WIDTH, p.y + PlayerPhysics.HEIGHT - SWEEP_HAIR,
                p.z + PlayerPhysics.HALF_WIDTH, dx, 0.0D, dz);
        p.x += clip.dx;
        p.z += clip.dz;
    }

    /** The same up by {@code dy}, or down, as far as the first ceiling or floor lets it. */
    void rise(BlockStates w, double dy) {
        clip.collideAll(w, p.x - PlayerPhysics.HALF_WIDTH, p.y, p.z - PlayerPhysics.HALF_WIDTH,
                p.x + PlayerPhysics.HALF_WIDTH, p.y + PlayerPhysics.HEIGHT, p.z + PlayerPhysics.HALF_WIDTH, 0.0D, dy, 0.0D);
        p.y += clip.dy;
    }

    /**
     * {@link InputRule#STOP}: true if no block's collision box (and no block not known) lies within {@code margin}
     * sideways of the box swept from this position to {@code (toX, toY, toZ)}. The floor and ceiling the box only
     * touches do not count (a hair is taken off the top and bottom). False for a way too long to look at ({@link
     * #SWEEP_MAX}). Does not change this object's state but its scratch list.
     */
    public boolean sweepFree(BlockStates w, double toX, double toY, double toZ, double margin) {
        double minX = Math.min(p.x, toX) - PlayerPhysics.HALF_WIDTH - margin;
        double maxX = Math.max(p.x, toX) + PlayerPhysics.HALF_WIDTH + margin;
        double minZ = Math.min(p.z, toZ) - PlayerPhysics.HALF_WIDTH - margin;
        double maxZ = Math.max(p.z, toZ) + PlayerPhysics.HALF_WIDTH + margin;
        double minY = Math.min(p.y, toY) + SWEEP_HAIR;
        double maxY = Math.max(p.y, toY) + PlayerPhysics.HEIGHT - SWEEP_HAIR;
        if (!(maxX - minX <= SWEEP_MAX && maxY - minY <= SWEEP_MAX && maxZ - minZ <= SWEEP_MAX)) {
            return false;
        }
        clip.boxes.clear();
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
                    clip.borderColumn(wall, i, k, y0, y1, minX, minY, minZ, maxX, maxY, maxZ);
                    if (clip.boxes.size() > 0 || clip.boxes.uncertain()) {
                        return false;
                    }
                    continue;
                }
                for (int j = y0; j < y1; j++) {
                    BlockShapes.collect(w, i, j, k, minX, minY, minZ, maxX, maxY, maxZ, clip.boxes);
                    if (clip.boxes.size() > 0 || clip.boxes.uncertain()) {
                        return false;
                    }
                }
            }
        }
        clip.boxes.addMeeting(w.solids(), minX, minY, minZ, maxX, maxY, maxZ);
        return clip.boxes.size() == 0;
    }

    /**
     * {@code isOffsetPositionInLiquid} right after the move, for the box it left. A side held against a wall is on its
     * face, give or take an ulp: if the row of blocks from there on decides, {@link PlayerPhysics#liftEither}.
     */
    boolean offsetFree(BlockStates w, double dx, double dy, double dz) {
        if (p.protocol >= Protocols.V1_13) {
            box.build();
        }
        double minX = box.minX + dx;
        double minY = box.minY + dy;
        double minZ = box.minZ + dz;
        double maxX = box.maxX + dx;
        double maxY = box.maxY + dy;
        double maxZ = box.maxZ + dz;
        if (!clip.empty(w, minX, minY, minZ, maxX, maxY, maxZ)) {
            return false;
        }
        // World.isAnyLiquid: floor(min) to floor(max), inclusive; from 1.9 to before ceil(max), so a box against a wall
        // does not reach the liquid beside it; from 26.3 floor(max) again. 1.7.10 starts one block lower on each
        // axis whose min is negative.
        boolean modern = Protocols.newerThan18(p.protocol) && p.protocol < Protocols.V26_3;
        int y0 = PlayerPhysics.floor(minY) - (p.legacy && minY < 0.0D ? 1 : 0);
        int y1 = PlayerPhysics.floor(modern ? Math.nextDown(maxY) : maxY);
        boolean free = !liquidBeside(w, minX, minZ, maxX, maxZ, y0, y1, modern ? -PlayerBox.TOUCH : 0.0D);
        // The client's own box, moved along with it (until 1.16.5), may be an ulp off the one rebuilt from its position:
        // past the face of a wall it reaches the liquid there, before it it does not.
        boolean near = liquidBeside(w, minX, minZ, maxX, maxZ, y0, y1, PlayerBox.TOUCH);
        p.liftEither = near && (free || !liquidBeside(w, minX, minZ, maxX, maxZ, y0, y1, -PlayerBox.TOUCH));
        return free;
    }

    /** A liquid in the columns of the box grown by {@code grow} to every side. */
    private boolean liquidBeside(BlockStates w, double minX, double minZ, double maxX, double maxZ, int y0,
            int y1, double grow) {
        return liquidIn(w, PlayerPhysics.floor(minX - grow) - (p.legacy && minX < 0.0D ? 1 : 0), y0,
                PlayerPhysics.floor(minZ - grow) - (p.legacy && minZ < 0.0D ? 1 : 0),
                PlayerPhysics.floor(maxX + grow), y1, PlayerPhysics.floor(maxZ + grow));
    }

    private boolean liquidIn(BlockStates w, int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        p.uncertain = true;
                        continue;
                    }
                    boolean liquid = BlockEffects.liquid(w, BlockStates.first(s));
                    if (BlockStates.twoStates(s) && w.table() != null) {
                        p.uncertain |= liquid != BlockEffects.liquid(w, BlockStates.second(s));
                    }
                    if (liquid) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
