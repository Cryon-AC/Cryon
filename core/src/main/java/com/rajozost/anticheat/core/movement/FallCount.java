package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * How far a 1.14+ player has fallen as its client counts it ({@link PlayerPhysics#fallDistance}), which decides
 * whether a sneaking player still holds an edge and whether powder snow catches it. A block it climbs, a cobweb, a berry
 * bush and water on the way start the count again: until 26.3 only a move of a block or more looks for them, along the
 * line of the feet; from 26.4 on {@link InsideWalk} asks for each block it meets.
 */
final class FallCount {

    /** This near a block's side the client's rounding may tell another way: the fall is not known then. */
    private static final double HAIR = 1.0E-6D;
    /** 1.21.9+: how far along the way a move looks. */
    private static final double REACH = 8.0D;

    /** A player that falls slower than this glides ({@link #glides}). */
    static final double SLOW = 0.5D;

    private final PlayerPhysics p;
    /** 26.4+: the move touched water. */
    private boolean wet;
    private double enter;
    private double leave;

    FallCount(PlayerPhysics p) {
        this.p = p;
    }

    void reset() {
        p.fallDistance = 0.0D;
        p.fallSlack = 0.0D;
    }

    private void unknown() {
        p.fallDistance = Double.NaN;
        p.fallSlack = 0.0D;
    }

    /** Before the move: Slow Falling and Levitation end the fall; until 1.19.4 only Slow Falling on the way down. */
    void held() {
        boolean holds = p.protocol >= Protocols.V1_20 ? p.own.slowFalling || p.own.levitation != 0
                : p.own.slowFalling && p.motionY <= 0.0D;
        if (holds) {
            reset();
        }
    }

    /** Levitation lifted the player after the move: until 1.19.4 that ends the fall, so not in a liquid or a glide. */
    void lifted() {
        if (p.protocol < Protocols.V1_20) {
            reset();
        }
    }

    /** The move from {@code start} to {@code end} was counted, and the client went to {@code sent} instead. */
    void follow(double start, double end, double sent) {
        if (p.fallDistance > 0.0D) {
            double more = Math.max(0.0D, start - sent) - Math.max(0.0D, start - end);
            p.fallDistance = Math.max(0.0D, p.fallDistance + more);
        }
    }

    /**
     * The client said whether it ended on the ground: landing ends its fall, whatever the closest tick did. {@code slack}:
     * how far from there it may have ended.
     */
    void sent(PlayerPhysics start, boolean ground, double slack) {
        if (ground) {
            reset();
        } else if (p.onGround && p.protocol != Protocols.V1_21_4) {
            p.fallDistance = start.fallDistance;
            p.fallSlack = start.fallSlack + slack;
            fell(p.y - start.y);
        }
    }

    /**
     * {@code checkSlowFallDistance}: a glide that hardly sinks has fallen a block at most, and just a block until 1.19.2.
     */
    void glides() {
        if (p.motionY > -SLOW && p.protocol < Protocols.V1_19_3) {
            p.fallDistance = 1.0D;
            p.fallSlack = 0.0D;
        } else if (p.motionY > -SLOW && !(p.fallDistance + p.fallSlack <= 1.0D)) {
            double least = Double.isNaN(p.fallDistance) ? 0.0D : p.fallDistance - p.fallSlack;
            p.fallSlack = Math.max(0.0D, 1.0D - Math.max(0.0D, least));
            p.fallDistance = 1.0D;
        }
    }

    /** That may have been so, or not. */
    void mayGlide() {
        if (!(p.fallDistance + p.fallSlack <= 1.0D)) {
            unknown();
        }
    }

    /** Water ends a fall, lava halves it. */
    void inLiquid() {
        if (p.inWater || wet) {
            reset();
        } else if (p.inLava) {
            p.fallDistance = p.protocol >= Protocols.V1_21_5 ? p.fallDistance * 0.5D
                    : (double) ((float) p.fallDistance * 0.5F);
        }
        wet = false;
    }

    /** {@code Entity.checkFallDamage} at the end of a move {@code ry} up. 1.21.4 leaves it to the server. */
    void moved(double ry) {
        if (p.onGround || p.protocol == Protocols.V1_21_4) {
            reset();
        } else {
            fell(ry);
        }
    }

    private void fell(double ry) {
        if (ry < 0.0D && !(p.inWater && p.protocol >= Protocols.V1_21_5)) {
            p.fallDistance = p.protocol >= Protocols.V1_21_5 ? p.fallDistance - (double) (float) ry
                    : p.protocol >= Protocols.V1_18_2 ? (double) ((float) p.fallDistance - (float) ry)
                    : (double) (float) (p.fallDistance - ry);
        }
    }

    /** 26.4+: the same behind the whole travel, from {@code y0}. */
    void travelled(double y0) {
        if (p.y < y0) {
            p.fallDistance -= p.y - y0;
        }
        inLiquid();
        if (p.onGround) {
            reset();
        }
    }

    /** {@code Entity.move} from 1.18.2 until 26.3: the move {@code dx, dy, dz} from where the player stands. */
    void along(BlockStates w, double dx, double dy, double dz) {
        double lsq = dx * dx + dy * dy + dz * dz;
        if (p.fallDistance == 0.0D || lsq < 1.0D || p.protocol < Protocols.V1_18_2 || p.protocol >= Protocols.V26_4) {
            return;
        }
        double part = p.protocol >= Protocols.V1_21_9 ? Math.min(1.0D, REACH / Math.sqrt(lsq)) : 1.0D;
        double x = dx * part;
        double y = dy * part;
        double z = dz * part;
        int x1 = PlayerPhysics.floor(Math.max(p.x, p.x + x));
        int y1 = PlayerPhysics.floor(Math.max(p.y, p.y + y));
        int z1 = PlayerPhysics.floor(Math.max(p.z, p.z + z));
        for (int i = PlayerPhysics.floor(Math.min(p.x, p.x + x)); i <= x1; i++) {
            for (int j = PlayerPhysics.floor(Math.min(p.y, p.y + y)); j <= y1; j++) {
                for (int k = PlayerPhysics.floor(Math.min(p.z, p.z + z)); k <= z1; k++) {
                    pass(w, i, j, k, x, y, z);
                }
            }
        }
    }

    private void pass(BlockStates w, int i, int j, int k, double x, double y, double z) {
        int s = w.state(i, j, k);
        if (!mayEnd(w, s)) {
            return;
        }
        if (s == BlockStates.UNKNOWN || BlockStates.twoStates(s)) {
            unknown();
            return;
        }
        double full = (double) (j + 1);
        int passed = passes(p.x, p.y, p.z, x, y, z, i, j, k, full);
        if (passed != 0 && !holds(w, s)) {
            // The client keeps the first surface it met of each water for all of its kind (FlowingFluid.shapes): with
            // water above that one it is the whole block.
            double own = p.fluids.waterTop(w, i, j, k, true);
            passed = passes(p.x, p.y, p.z, x, y, z, i, j, k, own) == passed ? passed : -1;
        }
        end(passed);
    }

    /** 26.4+: the first part of the move that meets the block, from {@code x, y, z}. */
    void meet(BlockStates w, int s, int i, int j, int k, double x, double y, double z, double dx, double dy,
              double dz) {
        if (BlockStates.twoStates(s)) {
            unknown();
            return;
        }
        if (holds(w, s) && dx * dx + dy * dy + dz * dz >= 1.0E-7D) {
            end(passes(x, y, z, dx, dy, dz, i, j, k, (double) (j + 1)));
        }
        if (BlockEffects.water(w, s)) {
            double top = p.fluids.waterTop(w, i, j, k, false);
            double low = Math.min(y, y + dy);
            if (Math.abs(low - top) < HAIR) {
                unknown();
            }
            wet |= low < top;
        }
    }

    /** Water, or what {@link #holds}, as far as the state is known. */
    static boolean mayEnd(BlockStates w, int s) {
        return s != 0 && (s == BlockStates.UNKNOWN || ends(w, BlockStates.first(s))
                || BlockStates.twoStates(s) && ends(w, BlockStates.second(s)));
    }

    private static boolean ends(BlockStates w, int s) {
        return holds(w, s) || BlockEffects.water(w, s);
    }

    /** {@code BlockTags.FALL_DAMAGE_RESETTING}. */
    private static boolean holds(BlockStates w, int s) {
        int kind = BlockEffects.kind(w, s);
        return kind == BlockTable.COBWEB || kind == BlockTable.BERRY_BUSH || BlockEffects.climbable(w, s);
    }

    private void end(int passed) {
        if (passed > 0) {
            reset();
        } else if (passed < 0) {
            unknown();
        }
    }

    /** Whether the line passes the block, {@code top} its highest: 1 yes, 0 no, -1 too near its side to tell. */
    private int passes(double x, double y, double z, double dx, double dy, double dz, int i, int j, int k, double top) {
        boolean wide = crosses(x, y, z, dx, dy, dz, i, j, k, top, HAIR);
        return wide != crosses(x, y, z, dx, dy, dz, i, j, k, top, -HAIR) ? -1 : wide ? 1 : 0;
    }

    private boolean crosses(double x, double y, double z, double dx, double dy, double dz, int i, int j, int k,
                            double top, double out) {
        enter = 0.0D;
        leave = 1.0D;
        side(x, dx, (double) i - out, (double) (i + 1) + out);
        side(y, dy, (double) j - out, top + out);
        side(z, dz, (double) k - out, (double) (k + 1) + out);
        return enter <= leave;
    }

    private void side(double v, double d, double low, double high) {
        if (d == 0.0D) {
            leave = v < low || v > high ? -1.0D : leave;
            return;
        }
        double a = (low - v) / d;
        double b = (high - v) / d;
        enter = Math.max(enter, Math.min(a, b));
        leave = Math.min(leave, Math.max(a, b));
    }
}
