package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * What one branch of an entity's view can be after the updates that arrived, as the viewer's release handles them
 * ({@link UpdateRules}, docs/CLIENT-1.9.md "Other entities"). Some updates leave two possibilities, and the same ones
 * come back with the next update: each is kept once, so there are never more than a few however many updates a client
 * handles in one tick. One per {@link Generation}, used by one thread at a time; no allocation.
 *
 * <ul>
 *   <li>A move targets the server position with 3 steps.</li>
 *   <li>A teleport too, its height lifted on 1.7 ({@link UpdateRules#teleportLift}). On 1.8-1.16.1 one within 1/32
 *       (y: 1/64) of the client's position keeps that position as the target, so the client stays where it is. A
 *       branch with a radius stands for positions within it: if all of them are near, each stays where it is, so
 *       the branch keeps its radius (no steps left: 0, which moves nothing, as steps towards itself do); if only
 *       some are, both: the staying and the moving one.</li>
 *   <li>The first teleport after a vehicle of unknown place comes from anywhere in view
 *       ({@link TrackedPlayer#onPutOff}).</li>
 *   <li>A rotation-only packet targets the server position, the shown position (the entity stops) or the running
 *       target ({@link UpdateRules#rotationOnly}); on 26.4+ it speeds up the rest of the way ({@link
 *       EntityInterpolation#steppedRotation}).</li>
 *   <li>ViaVersion's possible rotation-only packet after a teleport: both.</li>
 *   <li>1.21.9+: an update that restates the running target changes nothing if its rotation is the same too, which
 *       is not known for a move without delta or a teleport: both.</li>
 * </ul>
 */
final class UpdateWalk {

    /**
     * More than there can be: a branch is where it was, or near or around a new place, and goes to the last update's
     * target or stays; that leaves 4 after an update, and twice as many while one is handled.
     */
    private static final int MOST = 16;
    private static final int STRIDE = 8;
    private static final int X = 0;
    private static final int Y = 1;
    private static final int Z = 2;
    private static final int TX = 3;
    private static final int TY = 4;
    private static final int TZ = 5;
    private static final int R = 6;
    private static final int STEPS = 7;
    /** How far from a place the client's teleport rule keeps an entity where it is: the half diagonal of its box. */
    private static final double NEAR_RADIUS = EntityInterpolation.NEAR_RADIUS;

    private final double[] state = new double[MOST * STRIDE];
    int count;

    /** Begins with the branch whose ball and target stand at {@code from} in {@code branch}. */
    void begin(double[] branch, int from, int steps) {
        System.arraycopy(branch, from, state, 0, STEPS);
        state[STEPS] = steps;
        count = 1;
    }

    /** The client handles update {@code u}: how many possibilities there are then. */
    int handle(TrackedPlayer p, long u) {
        if (count == 1) {
            handle(p, u, 0);
            return count;
        }
        for (int o = 0; o < count * STRIDE; o += STRIDE) {
            // One that leaves two puts the other before itself.
            o = handle(p, u, o);
        }
        for (int o = STRIDE; o < count * STRIDE; o += STRIDE) {
            if (known(o)) {
                remove(o);
                o -= STRIDE;
            }
        }
        return count;
    }

    /** Ends a tick in each possibility, {@code applied} updates handled, and puts the results into {@code next}: how many. */
    int step(TrackedPlayer p, Generation next, boolean coarse, double clock, long applied) {
        for (int o = 0; o < count * STRIDE; o += STRIDE) {
            EntityInterpolation.step(p, next, coarse, state, o, (int) state[o + STEPS], clock, applied);
        }
        return count;
    }

    /** The possibility at {@code o} handles update {@code u}: where it stands afterwards. */
    private int handle(TrackedPlayer p, long u, int o) {
        UpdateQueue queue = p.queue;
        int slot = queue.slot(u);
        double x = queue.x[slot];
        double y = queue.shownY(slot);
        double z = queue.z[slot];
        switch (queue.kinds[slot]) {
            case UpdateQueue.KIND_PLACED:
                return place(queue.rules, o, x, y, z);
            case UpdateQueue.KIND_MAYBE_ROTATION:
                // Sent: restarts towards the teleport's position (a rotation-only packet up to 1.14.4). Or not.
                if (state[o + STEPS] == 3 && aimsAt(o, x, y, z)) {
                    return o;
                }
                aim(split(o) - STRIDE, x, y, z, 3);
                return o + STRIDE;
            case UpdateQueue.KIND_ROTATION:
                rotate(queue.rules, p.mobType(), o, x, y, z);
                return o;
            case UpdateQueue.KIND_TELEPORT:
                return queue.rules.nearTeleportStays ? teleport(o, x, y, z) : move(queue.rules, o, x, y, z);
            default:
                return move(queue.rules, o, x, y, z);
        }
    }

    private int move(UpdateRules rules, int o, double x, double y, double z) {
        if (rules.keepsRestatedTarget && state[o + STEPS] > 0 && aimsAt(o, x, y, z)) {
            // Restates the running target: a move without rotation (or a teleport with the same rotation) changes
            // nothing, one with a new rotation restarts the steps.
            if (state[o + STEPS] != 3) {
                o = split(o);
                state[o - STRIDE + STEPS] = 3;
            }
            return o;
        }
        aim(o, x, y, z, 3);
        return o;
    }

    private int teleport(int o, double x, double y, double z) {
        double[] s = state;
        double r = s[o + R];
        double ax = Math.abs(s[o + X] - x);
        double ay = Math.abs(s[o + Y] - y);
        double az = Math.abs(s[o + Z] - z);
        if (r == 0.0D) {
            if (ax < 0.03125D && ay < 0.015625D && az < 0.03125D) {
                aim(o, s[o + X], s[o + Y], s[o + Z], 3);
            } else {
                aim(o, x, y, z, 3);
            }
            return o;
        }
        if (ax < 0.03125D - r && ay < 0.015625D - r && az < 0.03125D - r) {
            aim(o, s[o + X], s[o + Y], s[o + Z], 0);
            return o;
        }
        if (!(ax >= 0.03125D + r || ay >= 0.015625D + r || az >= 0.03125D + r)) {
            // The positions it stands for take different sides of the client's test: the near ones stay.
            o = split(o);
            aim(o - STRIDE, s[o + X], s[o + Y], s[o + Z], 0);
        }
        aim(o, x, y, z, 3);
        return o;
    }

    /** From wherever its vehicle was: the ball around the new place holds it, there or on its way there. */
    private int place(UpdateRules rules, int o, double x, double y, double z) {
        if (rules.nearTeleportStays) {
            o = split(o);
            put(o - STRIDE, x, y, z, NEAR_RADIUS);
            aim(o - STRIDE, x, y, z, 0);
        }
        put(o, x, y, z, UpdateQueue.PUT_OFF_RADIUS);
        aim(o, x, y, z, 3);
        return o;
    }

    private void rotate(UpdateRules rules, int mobType, int o, double x, double y, double z) {
        double[] s = state;
        int steps = (int) s[o + STEPS];
        if (rules.rotationOnly == Protocols.ROTATION_STEPPED) {
            s[o + STEPS] = EntityInterpolation.steppedRotation(steps, mobType);
        } else if (rules.rotationOnly == Protocols.ROTATION_TO_SERVER) {
            aim(o, x, y, z, 3);
        } else if (rules.rotationOnly == Protocols.ROTATION_TO_TARGET && steps > 0) {
            s[o + STEPS] = 3;
        } else {
            // Towards where it is shown: it stays (a ball's positions each stay where they are).
            aim(o, s[o + X], s[o + Y], s[o + Z], s[o + R] > 0.0D ? 0 : 3);
        }
    }

    private boolean aimsAt(int o, double x, double y, double z) {
        return state[o + TX] == x && state[o + TY] == y && state[o + TZ] == z;
    }

    private void aim(int o, double x, double y, double z, int steps) {
        state[o + TX] = x;
        state[o + TY] = y;
        state[o + TZ] = z;
        state[o + STEPS] = steps;
    }

    private void put(int o, double x, double y, double z, double r) {
        state[o + X] = x;
        state[o + Y] = y;
        state[o + Z] = z;
        state[o + R] = r;
    }

    /** A copy of the possibility at {@code o} before it: where it stands now. */
    private int split(int o) {
        System.arraycopy(state, o, state, o + STRIDE, count * STRIDE - o);
        count++;
        return o + STRIDE;
    }

    private void remove(int o) {
        count--;
        System.arraycopy(state, o + STRIDE, state, o, count * STRIDE - o);
    }

    /** Whether the possibility at {@code o} is one before it. */
    private boolean known(int o) {
        for (int e = 0; e < o; e += STRIDE) {
            int i = 0;
            while (i < STRIDE && state[e + i] == state[o + i]) {
                i++;
            }
            if (i == STRIDE) {
                return true;
            }
        }
        return false;
    }
}
