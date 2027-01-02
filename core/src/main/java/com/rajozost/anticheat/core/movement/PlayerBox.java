package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The player's box, as the client has it: its bounds, and where they may be an ulp from the position's. */
final class PlayerBox {

    private final PlayerPhysics p;

    /**
     * The box is the client's own to the ulp on this axis: {@code setPosition} rebuilt it from {@link #setX}, {@link
     * #setY}, {@link #setZ} at a teleport (+- 0.3F, + 1.8F), and it has not moved along the axis since. A block it
     * overlaps by an ulp is one {@code calculateXOffset}, {@code calculateYOffset} and {@code calculateZOffset} ignore,
     * for as long as it stands there: compared without {@link #TOUCH}. 1.13+ clips within 1E-7 either way.
     */
    boolean exactX;
    boolean exactY;
    boolean exactZ;
    double setX;
    double setY;
    double setZ;
    /**
     * The last move was clipped to a face so near the world's zero on this axis that the clip may have rounded past it:
     * {@code box + (face - box)} is an ulp off the face when the box came from farther out than the face lies (from
     * 0.19 to -0.0625: -0.06250000000000003), and {@code calculateXOffset} and {@code calculateZOffset} ignore a face
     * the box is past. Until the player moves along the axis. Up to 1.12 (1.13+ clips within 1E-7). Or the client pushed
     * itself out of a block a teleport put it into ({@link StartScan#lookAround}): the sums of 0.1F may end there too.
     */
    boolean slipX;
    boolean slipZ;
    /** Takes the box to be past the faces it touches on this axis ({@link #slipX}). Input of the next tick. */
    boolean pastX;
    boolean pastZ;
    /**
     * An ulp of the position decides to which of two sides as near a block pushes the player ({@link StartScan}): not
     * the one it does from ours, at the first such point (bit 0), the second and so on. Input of the next tick.
     */
    int otherSides;

    double minX;
    double minY;
    double minZ;
    double maxX;
    double maxY;
    double maxZ;
    /** How far a block may reach into the box, per axis, and still only touch it ({@link #build}). */
    double marginX;
    double marginY;
    double marginZ;

    /*
     * The client keeps its bounding box and derives the position from it, so a box clipped to a wall ends exactly on
     * the block edge. Rebuilt from the sent position (+- 0.3F) it can land an ulp inside the wall (50.69999998807908 +
     * 0.3F = 51.00000000000001), where calculateXYZOffset would ignore the wall. Boxes this close count as touching.
     */
    static final double TOUCH = 1.0E-9D;
    /**
     * The same for the feet and head: the sent y is the box's bottom itself, only its height carries rounding. A jump
     * key in water and its sink leave a player 8.9E-10 below the floor ({@code 0.04F - 0.02}), who then runs into its
     * edge.
     */
    private static final double TOUCH_Y = 1.0E-11D;

    PlayerBox(PlayerPhysics p) {
        this.p = p;
    }

    void copyFrom(PlayerBox o) {
        exactX = o.exactX;
        exactY = o.exactY;
        exactZ = o.exactZ;
        setX = o.setX;
        setY = o.setY;
        setZ = o.setZ;
        slipX = o.slipX;
        slipZ = o.slipZ;
        pastX = o.pastX;
        pastZ = o.pastZ;
        otherSides = o.otherSides;
    }

    /** The next tick goes as our own position says: past no face, and pushed out to the side ours is nearer to. */
    void asOurs() {
        pastX = false;
        pastZ = false;
        otherSides = 0;
    }

    /** Whether the client's box may be an ulp past a face it touches: bit 0 along x, bit 1 along z. */
    int slips() {
        return (slipX ? 1 : 0) | (slipZ ? 2 : 0);
    }

    /**
     * Whether the client's box may stand an ulp in a block it touches, as a teleport or a rounded clip leaves it: it
     * goes along that one as before, and lands on its top. Bit 0 along x, bit 1 along z.
     */
    int overlaps() {
        return (exactX || slipX ? 1 : 0) | (exactZ || slipZ ? 2 : 0);
    }

    /**
     * The client may have moved along the axes since a teleport built the box ({@link #exactX}), and come back: against
     * a face it is past it as the teleport left it, or its own move ended on it.
     */
    void unsure() {
        slipX |= exactX;
        slipZ |= exactZ;
        exactX = false;
        exactZ = false;
    }

    /**
     * The client is still where {@code start} was on an axis: past the same faces, whatever the tick that was played
     * towards it from a motion not known did.
     */
    void stayed(PlayerPhysics start, ClientTick t) {
        slipX |= start.box.slipX && start.x == t.x;
        slipZ |= start.box.slipZ && start.z == t.z;
    }

    /** No face is near the box. */
    void clear() {
        slipX = false;
        slipZ = false;
    }

    /** Whether a move of {@code d} that clipped the box to {@code edge} may have rounded past it. */
    static boolean slipped(double d, double edge) {
        return Math.abs(edge) > TOUCH && Math.getExponent(d) >= Math.getExponent(edge);
    }

    void build() {
        if (exactX || exactY || exactZ || pastX || pastZ) {
            buildExact();
            return;
        }
        minX = p.x - PlayerPhysics.HALF_WIDTH;
        minY = p.y;
        minZ = p.z - PlayerPhysics.HALF_WIDTH;
        maxX = p.x + PlayerPhysics.HALF_WIDTH;
        maxY = p.y + height();
        maxZ = p.z + PlayerPhysics.HALF_WIDTH;
        double touch = touch();
        marginX = touch;
        marginY = p.protocol < Protocols.V1_13 ? TOUCH_Y : touch;
        marginZ = touch;
    }

    /** {@link #build} where the client's own is known to the ulp on an axis, or taken to be past a face. */
    private void buildExact() {
        boolean rebuilt = p.protocol < Protocols.V1_13;
        exactX = exactX && rebuilt && Math.abs(p.x - setX) <= TOUCH;
        exactY = exactY && rebuilt && Math.abs(p.y - setY) <= TOUCH;
        exactZ = exactZ && rebuilt && Math.abs(p.z - setZ) <= TOUCH;
        // The position is the middle of the box, which can be an ulp from the one it was built from.
        double cx = exactX ? setX : p.x;
        double cy = exactY ? setY : p.y;
        double cz = exactZ ? setZ : p.z;
        minX = cx - PlayerPhysics.HALF_WIDTH;
        minY = cy;
        minZ = cz - PlayerPhysics.HALF_WIDTH;
        maxX = cx + PlayerPhysics.HALF_WIDTH;
        maxY = cy + height();
        maxZ = cz + PlayerPhysics.HALF_WIDTH;
        double touch = touch();
        marginX = pastX ? -TOUCH : exactX ? 0.0D : touch;
        marginY = exactY ? 0.0D : rebuilt ? TOUCH_Y : touch;
        marginZ = pastZ ? -TOUCH : exactZ ? 0.0D : touch;
    }

    /** How far a box may reach into another and still be stopped by it: {@code VoxelShape.collideX} allows 1.0E-7. */
    private double touch() {
        return Protocols.modernCollision(p.protocol) ? 1.0E-7D : TOUCH;
    }

    /** The box height of the pose. */
    double height() {
        int pose = p.body & Body.POSE;
        return pose == Body.STANDING ? PlayerPhysics.HEIGHT : pose != Body.CROUCHING ? (double) 0.6F
                : Protocols.modernCollision(p.protocol) ? (double) 1.5F : (double) 1.65F;
    }
}
