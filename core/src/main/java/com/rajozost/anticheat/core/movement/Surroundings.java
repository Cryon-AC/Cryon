package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** Questions about the blocks around the player that need no state of the engine. */
final class Surroundings {

    /**
     * A liquid (or a block not known) overlapping the player's box grown by {@code margin} (a face touching is not).
     */
    static boolean liquidWithin(BlockStates w, PlayerPhysics p, double margin) {
        int x0 = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH - margin);
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH + margin - 1.0E-7D);
        int y0 = PlayerPhysics.floor(p.y - margin);
        int y1 = PlayerPhysics.floor(p.y + PlayerPhysics.HEIGHT + margin - 1.0E-7D);
        int z0 = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH - margin);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH + margin - 1.0E-7D);
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    if (BlockEffects.mayBeLiquid(w, w.state(x, y, z))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 1.14+: a ladder or vine in or right around the box (or a block not known there). The jump key then lifts the
     * player on it after the move ({@code (horizontalCollision || jumping) && onClimbable()}), in the air too. A move
     * of more than a block (a strong knockback) may end on one the start is not near.
     */
    static boolean climbJump(BlockStates w, PlayerPhysics p, ClientTick t) {
        if (w.protocol() < Protocols.V1_14) {
            return false;
        }
        return p.own.leatherBoots && (p.body & Body.IN_SNOW) != 0 || climbNear(w, p.x, p.y, p.z)
                || t.exact && !MoveReach.within(t.x - p.x, t.y - p.y, t.z - p.z, 1.0D) && climbNear(w, t.x, t.y, t.z);
    }

    static boolean climbNear(BlockStates w, double x, double y, double z) {
        return climbWithin(w, x, y, z, 1.0D, 2.0D);
    }

    /** A ladder or vine (or a block not known) where the feet are, or no further than {@code m}, {@code up} above. */
    static boolean climbWithin(BlockStates w, double x, double y, double z, double m, double up) {
        int x0 = PlayerPhysics.floor(x - m);
        int x1 = PlayerPhysics.floor(x + m);
        int y0 = PlayerPhysics.floor(y - m);
        int y1 = PlayerPhysics.floor(y + up);
        int z0 = PlayerPhysics.floor(z - m);
        int z1 = PlayerPhysics.floor(z + m);
        for (int bx = x0; bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    int s = w.state(bx, by, bz);
                    if (s == BlockStates.UNKNOWN || (s & BlockStates.OR_STATE) != 0
                            || BlockEffects.mayClimb(w, BlockStates.first(s))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * A liquid in or right around the box: the next tick may start in it, or (1.14-1.15) in the lava the last move
     * touched, wherever a teleport put the player since.
     */
    static boolean nearLiquid(BlockStates w, PlayerPhysics p) {
        if ((p.body & Body.TOUCHED_LAVA) != 0) {
            return true;
        }
        int x0 = PlayerPhysics.floor(p.x - 1.0D);
        int x1 = PlayerPhysics.floor(p.x + 1.0D);
        int y0 = PlayerPhysics.floor(p.y - 1.0D);
        int y1 = PlayerPhysics.floor(p.y + 2.0D);
        int z0 = PlayerPhysics.floor(p.z - 1.0D);
        int z1 = PlayerPhysics.floor(p.z + 1.0D);
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    if (BlockEffects.mayBeLiquid(w, w.state(x, y, z))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Plain full cubes at {@code floorY} in every column, and only air or plants above them up to {@code y1}. */
    static boolean openGround(BlockStates w, int floorY, int x0, int x1, int z0, int z1, int y1) {
        if (w.solids() != null) {
            return false;
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (w.borderWall(x, z) != 0) {
                    return false;
                }
                int f = w.state(x, floorY, z);
                if (f < 0 || BlockStates.twoStates(f) || !BlockEffects.plainFloor(w, f)) {
                    return false;
                }
                for (int y = floorY + 1; y <= y1; y++) {
                    int s = w.state(x, y, z);
                    if (s != 0 && (s < 0 || BlockStates.twoStates(s) || !BlockEffects.open(w, s))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Full cubes with the default slipperiness (0.6) and no landing or walking effect: any mix of them is the same
     * floor to the movement code (not ice, packed ice, slime; soul sand is not a full cube).
     */
    static final boolean[] PLAIN_FLOOR = new boolean[256];

    static {
        for (int id = 0; id < 256; id++) {
            PLAIN_FLOOR[id] = BlockShapes.fullCube(id) && id != 79 && id != 174 && id != 165;
        }
    }

    /** Blocks without a collision box or a movement effect (plants, torches, rails, redstone wire). */
    static final boolean[] OPEN = new boolean[256];

    static {
        for (int id : new int[]{0, 6, 27, 28, 31, 32, 37, 38, 39, 40, 50, 55, 59, 66, 75, 76, 83, 141, 142, 157, 175}) {
            OPEN[id] = true;
        }
    }
}
