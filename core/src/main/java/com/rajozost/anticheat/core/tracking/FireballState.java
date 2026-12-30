package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * One order in which a fireball's packets may have met the client's ticks ({@link Fireball}): the box of the places it
 * may have (one point for a 1.8 client), its slowest and its fastest motion, and how it speeds up. On each axis the
 * motion runs steadily towards its final speed and a tick keeps the order of two positions and of two motions, so every
 * state between the two ends stays between them.
 */
final class FireballState {

    /** {@code handleEntityTeleport} keeps a position this close (half of it in height). */
    private static final double NEAR = 0.03125D;
    private static final double MOTION_FACTOR = (double) 0.95F;
    private static final double SAME = 1.0e-9D;
    /** {@code Vec3.normalize}: a shorter vector becomes zero (1.21-1.21.1, then 1.21.2+). */
    private static final double SHORTEST_1_21 = 1.0E-4D;
    private static final double SHORTEST = (double) 1.0E-5F;
    /** What a tick adds to its motion before anyone turned it back ({@code AbstractHurtingProjectile}). */
    static final double POWER = 0.1D;

    private double x;
    private double y;
    private double z;
    private double toX;
    private double toY;
    private double toZ;
    private double mx;
    private double my;
    private double mz;
    private double fastX;
    private double fastY;
    private double fastZ;
    /** Up to 1.20.6 what each tick adds to its motion; from 1.21 on {@link #power} along the motion. */
    private double accX;
    private double accY;
    private double accZ;
    private double power;
    /** How many of the fireball's waiting packets it has applied. */
    int applied;
    /** Spawned and not destroyed. */
    boolean shown;
    /** A move or teleport may have lifted it out of a block. */
    boolean lifted;
    /** How far off the position may be: a lifted fireball does not ignore the close teleport this one ignored. */
    double radius;

    // ---- packets -----------------------------------------------------------------------------------------------

    void moveTo(double px, double py, double pz) {
        x = px;
        y = py;
        z = pz;
        toX = px;
        toY = py;
        toZ = pz;
        radius = 0.0D;
    }

    void motion(double vx, double vy, double vz) {
        mx = vx;
        my = vy;
        mz = vz;
        fastX = vx;
        fastY = vy;
        fastZ = vz;
    }

    void acceleration(double ax, double ay, double az) {
        accX = ax;
        accY = ay;
        accZ = az;
    }

    void power(double perTick) {
        power = perTick;
    }

    /** {@code handleEntityTeleport}: up to 1.16.1 a position already this close is kept ({@code nearStays}). */
    void teleport(boolean nearStays, double tx, double ty, double tz) {
        if (!nearStays || x - tx >= NEAR || tx - toX >= NEAR || y - ty >= NEAR / 2.0D || ty - toY >= NEAR / 2.0D
                || z - tz >= NEAR || tz - toZ >= NEAR) {
            moveTo(tx, ty, tz);
        } else if (x == toX && y == toY && z == toZ) {
            radius = lifted ? 2.0D * NEAR : 0.0D;
        } else {
            // Kept if it was this close, else moved.
            moveTo(tx, ty, tz);
            radius = NEAR;
        }
    }

    // ---- ticks -------------------------------------------------------------------------------------------------

    /** The client's tick after the pick. {@code flight}: {@link Protocols#fireballFlight}. */
    void advance(int flight) {
        if (flight == Protocols.FIREBALL_FASTER_THEN_MOVED) {
            // 1.21.2+: faster first, then along the motion, or stopped somewhere on it.
            slowest(flight);
            fastest(flight);
            moveOrStop();
            return;
        }
        // EntityFireball.onUpdate: move, then accelerate and slow down (motion factor 0.95F).
        x += Math.min(mx, fastX);
        y += Math.min(my, fastY);
        z += Math.min(mz, fastZ);
        toX += Math.max(mx, fastX);
        toY += Math.max(my, fastY);
        toZ += Math.max(mz, fastZ);
        slowest(flight);
        fastest(flight);
    }

    /** Up to {@code ticks} ticks the client may have run or not: the fastest state takes them, the slowest none. */
    void mayTick(int flight, int ticks) {
        for (int i = 0; i < ticks; i++) {
            if (flight == Protocols.FIREBALL_FASTER_THEN_MOVED) {
                fastest(flight);
            }
            moveOrStop();
            if (flight != Protocols.FIREBALL_FASTER_THEN_MOVED) {
                fastest(flight);
            }
        }
    }

    /** Along the motion, or stopped somewhere on it. */
    private void moveOrStop() {
        x += Math.min(0.0D, Math.min(mx, fastX));
        y += Math.min(0.0D, Math.min(my, fastY));
        z += Math.min(0.0D, Math.min(mz, fastZ));
        toX += Math.max(0.0D, Math.max(mx, fastX));
        toY += Math.max(0.0D, Math.max(my, fastY));
        toZ += Math.max(0.0D, Math.max(mz, fastZ));
    }

    /** The motion's own tick in the slowest state. */
    private void slowest(int flight) {
        double length = length(flight, mx, my, mz);
        mx = faster(mx, accX, length);
        my = faster(my, accY, length);
        mz = faster(mz, accZ, length);
    }

    /** The same in the fastest state. */
    private void fastest(int flight) {
        double length = length(flight, fastX, fastY, fastZ);
        fastX = faster(fastX, accX, length);
        fastY = faster(fastY, accY, length);
        fastZ = faster(fastZ, accZ, length);
    }

    /** {@code v} a tick later: up to 1.20.6 ({@code length} -1) plus {@code a}, 1.21+ plus its power along itself. */
    private double faster(double v, double a, double length) {
        double gain = length < 0.0D ? a : length == 0.0D ? 0.0D : v / length * power;
        return (v + gain) * MOTION_FACTOR;
    }

    /** The motion's length as {@code movement.normalize()} divides by it: 0 if it gives zero, -1 up to 1.20.6. */
    private static double length(int flight, double vx, double vy, double vz) {
        if (flight == Protocols.FIREBALL_ACCELERATED) {
            return -1.0D;
        }
        double length = Math.sqrt(vx * vx + vy * vy + vz * vz);
        return length < (flight == Protocols.FIREBALL_FASTER_THEN_MOVED ? SHORTEST : SHORTEST_1_21) ? 0.0D : length;
    }

    // ---- as a whole --------------------------------------------------------------------------------------------

    void copyFrom(FireballState from) {
        x = from.x;
        y = from.y;
        z = from.z;
        toX = from.toX;
        toY = from.toY;
        toZ = from.toZ;
        mx = from.mx;
        my = from.my;
        mz = from.mz;
        fastX = from.fastX;
        fastY = from.fastY;
        fastZ = from.fastZ;
        accX = from.accX;
        accY = from.accY;
        accZ = from.accZ;
        power = from.power;
        applied = from.applied;
        shown = from.shown;
        lifted = from.lifted;
        radius = from.radius;
    }

    /** Whether every tick and packet from now on does the same to both. */
    boolean same(FireballState o) {
        if (applied != o.applied || shown != o.shown) {
            return false;
        }
        return !shown || lifted == o.lifted && radius == o.radius && same(x, o.x) && same(y, o.y) && same(z, o.z)
                && same(toX, o.toX) && same(toY, o.toY) && same(toZ, o.toZ) && same(mx, o.mx) && same(my, o.my)
                && same(mz, o.mz) && same(fastX, o.fastX) && same(fastY, o.fastY) && same(fastZ, o.fastZ)
                && same(accX, o.accX) && same(accY, o.accY) && same(accZ, o.accZ) && same(power, o.power);
    }

    private static boolean same(double a, double b) {
        return Math.abs(a - b) < SAME;
    }

    /** The boxes of all its positions; one that may be lifted reaches {@code lift} higher. */
    Aabb bounds(double halfWidth, double height, double lift, Aabb out) {
        return out.set(x - halfWidth, y, z - halfWidth, toX + halfWidth, toY + height + (lifted ? lift : 0.0D),
                toZ + halfWidth);
    }

    double z() {
        return z;
    }
}
