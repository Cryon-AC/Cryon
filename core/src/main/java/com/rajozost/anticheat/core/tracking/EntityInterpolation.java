package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;

import static com.rajozost.anticheat.core.tracking.Generation.INC_BITS;

/** One client tick of a tracked entity that interpolates towards one target ({@link QueueRows}: 26.3+ viewers). */
final class EntityInterpolation {

    /** {@code 1 - 1/inc}: the radius factor of an interpolation step with {@code inc} steps left. */
    private static final double KEEP_2 = 1.0D - 1.0D / 2.0D;
    private static final double KEEP_3 = 1.0D - 1.0D / 3.0D;
    /** The ball around a teleport with every position the client's near rule keeps: 1/32, 1/64 and 1/32 off it. */
    private static final double NEAR_RADIUS = 3.0D / 64.0D;
    /** {@code 1.0 / 3}: the first step of a release that interpolates by fraction ({@link UpdateRules#lerpsByFraction}). */
    private static final double THIRD = 1.0D / 3.0D;
    // 26.4+ SteppedInterpolationHandler under ViaVersion (one step of weight 3 per move, startImmediately; 3 ticks):
    // per tick advanceByWeight = totalWeight / remainingTicks, the position moves by advanceByWeight / weight of the way
    // left, or lands on the target when that is no less than the step's weight. A rotation-only packet adds a step of
    // the type's update interval (players 2, mobs 3) at the target and sets 3 ticks again. Phases with a step left:
    // 3, 2, 1 as before (1F / 3F, a half, then exactly on the target), and after a rotation-only packet:
    /** Weights (3, 2 + 0, 3): from 3 steps left; players {@code (5F / 3F) / 3F}, mobs (3, 3, 3) {@code 2F / 3F}. */
    private static final int STEPPED_B = 4;
    /** Players only, (3, 4, 3) after two: {@code (7F / 3F) / 3F}. Mobs land on the target ((3, 6, 3)). */
    private static final int STEPPED_C = 5;
    /** From 2 steps left: players (2, 2, 3) {@code (4F / 3F) / 2F}, mobs (2, 3, 3) {@code (5F / 3F) / 2F}. */
    private static final int STEPPED_D = 6;
    /** {@code 1F / 3F}: the first step of a 26.4+ move. */
    private static final double STEPPED_THIRD = (double) (1.0F / 3.0F);
    private static final double PLAYER_B = (double) ((1.0F * 5.0F / 3.0F) / 3.0F);
    private static final double PLAYER_C = (double) ((1.0F * 7.0F / 3.0F) / 3.0F);
    private static final double PLAYER_D = (double) ((1.0F * 4.0F / 3.0F) / 2.0F);
    private static final double MOB_B = (double) ((1.0F * 6.0F / 3.0F) / 3.0F);
    private static final double MOB_D = (double) ((1.0F * 5.0F / 3.0F) / 2.0F);

    private EntityInterpolation() {
    }

    /**
     * Applies updates {@code from} to {@code count} to a branch in the given state, steps it once and inserts it, as
     * the viewer's release does ({@link UpdateRules}, docs/CLIENT-1.9.md "Other entities"):
     *
     * <ul>
     *   <li>A move targets the server position with 3 steps.</li>
     *   <li>A teleport too, its height lifted on 1.7 ({@link UpdateRules#teleportLift}). On 1.8-1.16.1 one within 1/32
     *       (y: 1/64) of the client's position keeps that position as the target, so the client stays where it is. A
     *       branch with a radius stands for positions within it: if all of them are near, each stays where it is, so
     *       the branch keeps its radius (no steps left: 0, which moves nothing, as steps towards itself do); if only
     *       some are, both successors are built, the staying and the moving one.</li>
     *   <li>The first teleport after a vehicle of unknown place comes from anywhere in view ({@link TrackedPlayer#onPutOff}).</li>
     *   <li>A rotation-only packet targets the server position, the shown position (the entity stops) or the running
     *       target ({@link UpdateRules#rotationOnly}); on 26.4+ it speeds up the rest of the way ({@link
     *       #steppedRotation}).</li>
     *   <li>26.4+ steps by float fractions and lands exactly on the target ({@link #steppedFraction}).</li>
     *   <li>ViaVersion's possible rotation-only packet after a teleport: both successors.</li>
     *   <li>1.21.9+: an update that restates the running target changes nothing if its rotation is the same too, which
     *       is not known for a move without delta or a teleport: both successors.</li>
     * </ul>
     * Recursion only where both successors are built.
     */
    static void emit(TrackedPlayer p, Generation next, boolean coarse, double px, double py, double pz, double tx,
                     double ty, double tz, double r, double clock, int inc, long from, long count) {
        UpdateQueue queue = p.queue;
        UpdateRules rules = queue.rules;
        for (long u = from; u < count; u++) {
            int slot = queue.slot(u);
            byte kind = queue.kinds[slot];
            double ux = queue.x[slot];
            double uy = queue.shownY(slot);
            double uz = queue.z[slot];
            if (kind == UpdateQueue.KIND_PLACED) {
                // From wherever its vehicle was: the ball around the new place holds it, there or on its way there.
                if (rules.nearTeleportStays) {
                    emit(p, next, coarse, ux, uy, uz, ux, uy, uz, NEAR_RADIUS, clock, 0, u + 1, count);
                }
                px = tx = ux;
                py = ty = uy;
                pz = tz = uz;
                r = UpdateQueue.PUT_OFF_RADIUS;
                inc = 3;
                continue;
            }
            if (kind == UpdateQueue.KIND_MAYBE_ROTATION) {
                // Sent: restarts towards the teleport's position (a rotation-only packet up to 1.14.4). Or not.
                emit(p, next, coarse, px, py, pz, ux, uy, uz, r, clock, 3, u + 1, count);
                continue;
            }
            if (kind == UpdateQueue.KIND_ROTATION) {
                int rule = rules.rotationOnly;
                if (rule == Protocols.ROTATION_STEPPED) {
                    inc = steppedRotation(inc, p.mobType());
                    continue;
                }
                if (rule == Protocols.ROTATION_TO_SERVER) {
                    tx = ux;
                    ty = uy;
                    tz = uz;
                    inc = 3;
                } else if (rule == Protocols.ROTATION_TO_TARGET && inc > 0) {
                    inc = 3;
                } else {
                    // Towards where it is shown: it stays (a ball's positions each stay where they are).
                    tx = px;
                    ty = py;
                    tz = pz;
                    inc = r > 0.0D ? 0 : 3;
                }
                continue;
            }
            if (kind == UpdateQueue.KIND_TELEPORT && rules.nearTeleportStays) {
                double ax = Math.abs(px - ux);
                double ay = Math.abs(py - uy);
                double az = Math.abs(pz - uz);
                boolean nearTeleport = ax < 0.03125D && ay < 0.015625D && az < 0.03125D;
                if (r > 0.0D) {
                    boolean surelyNear = ax < 0.03125D - r && ay < 0.015625D - r && az < 0.03125D - r;
                    boolean surelyFar = ax >= 0.03125D + r || ay >= 0.015625D + r || az >= 0.03125D + r;
                    if (!surelyNear && !surelyFar) {
                        // The positions it stands for take different sides of the client's test: the near ones stay.
                        emit(p, next, coarse, px, py, pz, px, py, pz, r, clock, 0, u + 1, count);
                    }
                    nearTeleport = surelyNear;
                }
                if (nearTeleport) {
                    tx = px;
                    ty = py;
                    tz = pz;
                    inc = r > 0.0D ? 0 : 3;
                    continue;
                }
            }
            if (rules.keepsRestatedTarget && inc > 0 && ux == tx && uy == ty && uz == tz) {
                // Restates the running target: a move without rotation (or a teleport with the same rotation) changes
                // nothing, one with a new rotation restarts the steps.
                emit(p, next, coarse, px, py, pz, tx, ty, tz, r, clock, 3, u + 1, count);
                continue;
            }
            tx = ux;
            ty = uy;
            tz = uz;
            inc = 3;
        }
        // One interpolation step: p + (t - p) / inc (1.20.2+: p + (1 / inc) * (t - p)) and r * (1 - 1 / inc). Dividing
        // by 1 or 2 is exact and so is multiplying by 1/2 or 1, so those take the cheap form with the same result in
        // both; only a third rounds differently.
        if (rules.stepped && inc != 0) {
            double a = steppedFraction(inc, p.mobType());
            if (a >= 1.0D) {
                // The step's whole weight: exactly on the target.
                px = tx;
                py = ty;
                pz = tz;
                r = 0.0D;
                inc = 0;
            } else {
                px = px + a * (tx - px);
                py = py + a * (ty - py);
                pz = pz + a * (tz - pz);
                r = r * (1.0D - a);
                inc = inc == 3 ? 2 : 1;
            }
        } else if (inc == 3) {
            if (rules.lerpsByFraction) {
                px = px + THIRD * (tx - px);
                py = py + THIRD * (ty - py);
                pz = pz + THIRD * (tz - pz);
            } else {
                px = px + (tx - px) / 3.0D;
                py = py + (ty - py) / 3.0D;
                pz = pz + (tz - pz) / 3.0D;
            }
            r = r * KEEP_3;
            inc = 2;
        } else if (inc == 2) {
            px = px + (tx - px) * 0.5D;
            py = py + (ty - py) * 0.5D;
            pz = pz + (tz - pz) * 0.5D;
            r = r * KEEP_2;
            inc = 1;
        } else if (inc == 1) {
            px = px + (tx - px);
            py = py + (ty - py);
            pz = pz + (tz - pz);
            r = r * 0.0D;
            inc = 0;
        }
        if (!next.insert(coarse, px, py, pz, tx, ty, tz, r, clock, count << INC_BITS | inc)) {
            p.lose();
        }
    }

    /** 26.4+: the share of the way left a branch with {@code inc} steps left moves in its next tick (1: all of it). */
    private static double steppedFraction(int inc, int mobType) {
        switch (inc) {
            case 3:
                return STEPPED_THIRD;
            case 2:
                return 0.5D;
            case STEPPED_B:
                return mobType < 0 ? PLAYER_B : MOB_B;
            case STEPPED_C:
                return PLAYER_C;
            case STEPPED_D:
                return mobType < 0 ? PLAYER_D : MOB_D;
            default:
                return 1.0D;
        }
    }

    /**
     * 26.4+: the steps left after a rotation-only packet. One that already lands on the target next tick, or at rest,
     * stays so; the others get there sooner.
     */
    private static int steppedRotation(int inc, int mobType) {
        switch (inc) {
            case 3:
                return STEPPED_B;
            case STEPPED_B:
                return mobType < 0 ? STEPPED_C : 1;
            case 2:
                return STEPPED_D;
            case 0:
                return 0;
            default:
                return 1;
        }
    }
}
