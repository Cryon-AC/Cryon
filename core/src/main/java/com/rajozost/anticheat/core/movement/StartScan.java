package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * What the blocks do to the player where its tick starts, before its move: looked up once for all the inputs of one
 * start.
 */
final class StartScan {

    private final PlayerPhysics p;
    private final BoxClip clip;
    private final Footing footing;
    private final PlayerBox box;
    private final WaterFlow flowing;

    private boolean recalls;
    boolean recalled;
    private boolean water;
    private boolean lava;
    private boolean unsure;
    private boolean flows;
    private double flowX;
    private double flowY;
    private double flowZ;
    /** The motion {@link #pushOut} set, NaN: none. */
    private double outX = Double.NaN;
    private double outZ = Double.NaN;
    /** The points that {@link #pushOut} could push to two sides, since this was last set to 0. */
    int ties;
    /** NaN and -1: not looked up yet. */
    private float slip = Float.NaN;
    private boolean slipUnsure;
    private int ladder = -1;
    private boolean ladderUnsure;

    /** {@code (double) this.width * 0.35D}. */
    private static final double PUSH_OFFSET = (double) 0.6F * 0.35D;
    /** The distance to a neighbour that is not open. */
    private static final double CLOSED = 9999.0D;
    private int tied;

    StartScan(PlayerPhysics p, BoxClip clip, Footing footing, PlayerBox box, WaterFlow flowing) {
        this.p = p;
        this.clip = clip;
        this.footing = footing;
        this.box = box;
        this.flowing = flowing;
    }

    /** Water (and its push along the flow), lava and the push out of blocks where the tick starts. */
    void lookAround(BlockStates w, boolean modern, boolean pushed) {
        p.inWater = flowing.handleWater(w, pushed);
        outX = Double.NaN;
        outZ = Double.NaN;
        if (recalls) {
            flows = flowing.flows;
            flowX = flowing.flowedX;
            flowY = flowing.flowedY;
            flowZ = flowing.flowedZ;
        }
        if (modern) {
            // 1.9+ push out with their own rules (1.14: moveTowardsClosestSpace): not played, a push is uncertain.
            pushOutModern(w);
        } else {
            tied = 0;
            // EntityPlayerSP.onLivingUpdate pushes the player out of normal cubes at four points.
            pushOut(w, p.x - PUSH_OFFSET, p.z + PUSH_OFFSET);
            pushOut(w, p.x - PUSH_OFFSET, p.z - PUSH_OFFSET);
            pushOut(w, p.x + PUSH_OFFSET, p.z - PUSH_OFFSET);
            pushOut(w, p.x + PUSH_OFFSET, p.z + PUSH_OFFSET);
            ties = Math.max(ties, tied);
            box.otherSides = 0;
        }
        if (recalls) {
            water = p.inWater;
            lava = p.inLava;
            unsure = p.uncertain;
            recalled = true;
        }
    }

    /** The client pushed itself out of a block along the axis in this tick (up to 1.8). */
    boolean pushedX() {
        return !Double.isNaN(outX);
    }

    boolean pushedZ() {
        return !Double.isNaN(outZ);
    }

    /** {@link #lookAround} of another input from the same start. */
    void again() {
        p.inWater = water;
        p.inLava = lava;
        p.uncertain = unsure;
        if (flows) {
            p.motionX += flowX;
            p.motionY += flowY;
            p.motionZ += flowZ;
        }
        if (!Double.isNaN(outX)) {
            p.motionX = outX;
        }
        if (!Double.isNaN(outZ)) {
            p.motionZ = outZ;
        }
    }

    /**
     * The next ticks all start in the same place among the same blocks (only their motion, keys and flags differ): what
     * the blocks there do before the move is looked up once. Until {@link #forget}.
     */
    void recall() {
        forget();
        recalls = true;
    }

    void forget() {
        recalls = false;
        recalled = false;
        slip = Float.NaN;
        ladder = -1;
    }

    /** {@link Footing#slipperiness(BlockStates)} where the tick starts. */
    float startSlip(BlockStates w) {
        if (slip == slip) {
            p.uncertain |= slipUnsure;
            return slip;
        }
        boolean before = p.uncertain;
        p.uncertain = false;
        float slip = footing.slipperiness(w);
        if (recalls) {
            this.slip = slip;
            slipUnsure = p.uncertain;
        }
        p.uncertain |= before;
        return slip;
    }

    /** {@link PlayerPhysics#onLadder(BlockStates)} where the tick starts. */
    boolean startLadder(BlockStates w) {
        if (ladder >= 0) {
            p.uncertain |= ladderUnsure;
            return ladder == 1;
        }
        boolean before = p.uncertain;
        p.uncertain = false;
        boolean ladder = onLadder(w);
        if (recalls) {
            this.ladder = ladder ? 1 : 0;
            ladderUnsure = p.uncertain;
        }
        p.uncertain |= before;
        return ladder;
    }

    /**
     * {@code EntityPlayerSP.pushOutOfBlocks} at one point (feet + 0.5): if the cell or the one above holds a normal
     * cube, the motion towards the nearest open neighbour (west, east, north, south) becomes 0.1.
     * Where one along x and one along z are as near ({@link #ties}), an ulp of the position decides, which a client
     * that left positions out does not share with ours: {@link PlayerBox#otherSides}.
     */
    private void pushOut(BlockStates w, double px, double pz) {
        int bx = PlayerPhysics.floor(px);
        int by = PlayerPhysics.floor(p.y + 0.5D);
        int bz = PlayerPhysics.floor(pz);
        int open = openSpace(w, bx, by, bz);
        if (open != 0) {
            return; // open, or not known (uncertain is set)
        }
        // Vanilla asks for all four, so a neighbour that is not known makes the push unknown.
        double west = openSpace(w, bx - 1, by, bz) == 1 ? px - (double) bx : CLOSED;
        double east = openSpace(w, bx + 1, by, bz) == 1 ? 1.0D - (px - (double) bx) : CLOSED;
        double north = openSpace(w, bx, by, bz - 1) == 1 ? pz - (double) bz : CLOSED;
        double south = openSpace(w, bx, by, bz + 1) == 1 ? 1.0D - (pz - (double) bz) : CLOSED;
        double near = Math.min(Math.min(west, east), Math.min(north, south));
        if (near == CLOSED) {
            return;
        }
        double alongX = Math.min(west, east);
        boolean x = alongX == near;
        if (Math.abs(alongX - Math.min(north, south)) <= Margins.LANDED) {
            x ^= (box.otherSides >> tied & 1) != 0;
            tied++;
        }
        double f = (double) 0.1F;
        if (x) {
            p.motionX = outX = west <= east ? -f : f;
        } else {
            p.motionZ = outZ = north <= south ? -f : f;
        }
    }

    /**
     * {@code EntityPlayerSP.isOpenBlockSpace}: 1 if neither the cell nor the one above is a normal cube, 0 if one is,
     * -1 if not known (and the tick is uncertain).
     */
    private int openSpace(BlockStates w, int bx, int by, int bz) {
        int s = w.state(bx, by, bz);
        int a = w.state(bx, by + 1, bz);
        if (s == BlockStates.UNKNOWN || a == BlockStates.UNKNOWN || !Materials.openKnown(s >>> 4)
                || !Materials.openKnown(a >>> 4)) {
            p.uncertain = true;
            return -1;
        }
        return s >>> 4 != 36 && BlockShapes.normalCube(s >>> 4) || a >>> 4 != 36 && BlockShapes.normalCube(a >>> 4) ? 0
                : 1;
    }

    /**
     * 1.9+ push out of blocks (not played): at the four points of {@link #pushOut}, a cell whose boxes reach into the
     * box's height there would push. Only a box already inside a block meets one (a 1.14+ crouching or crawling pose
     * under a low ceiling); the tick is then uncertain.
     */
    void pushOutModern(BlockStates w) {
        // The four points are the corners of a rectangle, so their cells are every cell from (x0, z0) to (x1, z1):
        // one collect over them, then each box against the cell it lies in (the query of one point).
        int x0 = PlayerPhysics.floor(p.x - PUSH_OFFSET);
        int x1 = PlayerPhysics.floor(p.x + PUSH_OFFSET);
        int z0 = PlayerPhysics.floor(p.z - PUSH_OFFSET);
        int z1 = PlayerPhysics.floor(p.z + PUSH_OFFSET);
        // LocalPlayer.blocked took the box's own height up to 1.16.1: a hair into the floor (a lava's lift) counts.
        double hair = p.protocol >= Protocols.V1_16_2 ? 1.0E-7D : 0.0D;
        double minY = p.y + hair;
        double maxY = p.y + box.height() - hair;
        clip.blocks(w, x0 + 1.0E-7D, minY, z0 + 1.0E-7D, x1 + 1.0D - 1.0E-7D, maxY, z1 + 1.0D - 1.0E-7D);
        if (p.uncertain) {
            return;
        }
        for (int i = 0; i < clip.boxes.size(); i++) {
            for (int cx = x0; cx <= x1; cx++) {
                for (int cz = z0; cz <= z1; cz++) {
                    if (clip.boxes.maxX(i) > cx + 1.0E-7D && clip.boxes.minX(i) < cx + 1.0D - 1.0E-7D
                            && clip.boxes.maxY(i) > minY && clip.boxes.minY(i) < maxY
                            && clip.boxes.maxZ(i) > cz + 1.0E-7D && clip.boxes.minZ(i) < cz + 1.0D - 1.0E-7D) {
                        p.uncertain = true;
                        return;
                    }
                }
            }
        }
    }

    /** {@code EntityLivingBase.isOnLadder}: a ladder or vine in the cell of the feet, but not a vine it glides through. */
    boolean onLadder(BlockStates w) {
        int x = PlayerPhysics.floor(p.x);
        int y = PlayerPhysics.floor(p.y);
        int z = PlayerPhysics.floor(p.z);
        int s = w.state(x, y, z);
        if (s == BlockStates.UNKNOWN) {
            p.uncertain = true;
            return false;
        }
        if (w.table() == null) {
            return Materials.ladder(s >>> 4);
        }
        s = BlockStates.first(s);
        if ((p.body & Body.GLIDES) != 0 && p.protocol >= Protocols.V1_21_11 && BlockEffects.vine(w, s)) {
            return false;
        }
        p.uncertain |= BlockEffects.climbsUnsure(w, s, x, y, z);
        return BlockEffects.climbs(w, s, x, y, z);
    }

    /** As {@link #onLadder}, or powder snow in leather boots, which a wall or the jump key lifts a player out of. */
    boolean lifts(BlockStates w) {
        if (onLadder(w)) {
            return true;
        }
        p.uncertain |= p.own.unsure(Worn.LEATHER) && inSnow(w, Body.IN_SNOW);
        return p.own.leatherBoots && inSnow(w, Body.IN_SNOW);
    }

    /** {@code before}: where {@link PlayerPhysics#body} says that it began the tick in some. */
    private boolean inSnow(BlockStates w, int before) {
        return w.table() != null && (p.protocol >= Protocols.V1_21_5 ? (p.body & before) != 0
                : inKind(w, BlockTable.POWDER_SNOW));
    }

    /** The feet are in a block of this {@link BlockTable#kind}. */
    boolean inKind(BlockStates w, int kind) {
        int s = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y), PlayerPhysics.floor(p.z));
        return s > 0 && BlockEffects.kind(w, BlockStates.first(s)) == kind;
    }

    /**
     * {@code isOnLadder} where the move ended: with {@code isCollidedHorizontally} it lifts the player (0.2) after the
     * move, also when the move started off the ladder. A block not known is none (as at the start). Or what lifts it as
     * a ladder does ({@link #lifts}).
     */
    boolean endsOnLadder(BlockStates w) {
        int x = PlayerPhysics.floor(p.x);
        int y = PlayerPhysics.floor(p.y);
        int z = PlayerPhysics.floor(p.z);
        int s = w.state(x, y, z);
        return w.table() == null ? Materials.ladder(s >> 4)
                : s > 0 && BlockEffects.climbs(w, BlockStates.first(s), x, y, z)
                        || p.own.leatherBoots && inSnow(w, Body.WAS_IN_SNOW);
    }
}
