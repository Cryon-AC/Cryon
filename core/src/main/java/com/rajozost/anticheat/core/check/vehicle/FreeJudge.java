package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.vehicle.FreePhysics;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;

/**
 * How far a happy ghast, or a nautilus that may be in water, went from where its keys and its look take it. Main thread.
 * The blocks are only read when it is not exactly there. See {@code docs/checks/vehicle.md}.
 */
final class FreeJudge {

    /** The client's sines come from a table. */
    static final double ROUNDING = 1.0E-5D;
    private static final double SIDE = 0.1D;
    private static final double CURRENT = 0.014D;
    /** {@link #miss}: it is not known what these blocks do to it. */
    static final double NOT_KNOWN = -1.0D;

    private final double[] push = new double[3];
    private boolean dashed;

    /** The blocks per tick it is off, at most {@code enough} if that is near enough; {@link #NOT_KNOWN}. */
    double miss(VehicleMove m, VehicleWorld world, double enough, boolean mayDash) {
        boolean ghast = m.kind == ConnectionEvents.VEHICLE_GHAST;
        double drag = ghast ? FreePhysics.GHAST_DRAG : FreePhysics.NAUTILUS_DRAG;
        FreePhysics.push(ghast, m.speed, m.keys, m.yaw, m.pitch, push);
        dashed = false;
        double off = Double.MAX_VALUE;
        for (int i = 0; i < m.count; i++) {
            off = Math.min(off, exact(m, i * 3, i > 0 ? 1.0D : drag));
        }
        if (off <= enough) {
            return off;
        }
        // Put back, its last move was somewhere else: what stopped it there is not known.
        int around = around(m, world) | (m.putBack ? VehicleWorld.UNKNOWN : 0);
        if ((around & VehicleWorld.ODD) != 0) {
            return NOT_KNOWN;
        }
        boolean stopped = (around & (VehicleWorld.SOLID | VehicleWorld.UNKNOWN)) != 0;
        boolean calm = (around & (VehicleWorld.FLOWING | VehicleWorld.UNKNOWN)) == 0;
        boolean swims = ghast ? (around & (VehicleWorld.WATER | VehicleWorld.LAVA)) == 0 : swam(m, world);
        if (stopped || !calm || !swims) {
            double least = Double.MAX_VALUE;
            for (int i = 0; i < m.count; i++) {
                double keeps = i > 0 ? 1.0D : ghast || swims ? drag : FreePhysics.GHAST_DRAG;
                least = Math.min(least, ghast || swims ? held(m, i * 3, keeps, stopped) : farthest(m, i * 3, keeps, stopped));
            }
            off = Math.min(off, Math.max(0.0D, calm ? least : least - CURRENT));
        }
        if (off > enough && mayDash) {
            dashed = true;
            off -= FreePhysics.NAUTILUS_DASH * m.speed * m.jumpScale;
        }
        return Math.max(0.0D, off);
    }

    /** The last {@link #miss} needed the dash that waits. */
    boolean dashed() {
        return dashed;
    }

    private double exact(VehicleMove m, int at, double drag) {
        double x = FreePhysics.miss(m.x - m.fromX, m.motions[at] * drag, push[0]);
        double y = FreePhysics.miss(m.dy(), m.motions[at + 1] * drag, push[1]);
        double z = FreePhysics.miss(m.z - m.fromZ, m.motions[at + 2] * drag, push[2]);
        return Math.sqrt(x * x + y * y + z * z);
    }

    /** Where blocks may have stopped it, or a fluid slowed it. */
    private double held(VehicleMove m, int at, double drag, boolean stopped) {
        double x = FreePhysics.stoppedMiss(m.x - m.fromX, m.motions[at] * drag, push[0]);
        double y = FreePhysics.stoppedMiss(m.dy(), m.motions[at + 1] * drag, push[1]);
        double z = FreePhysics.stoppedMiss(m.z - m.fromZ, m.motions[at + 2] * drag, push[2]);
        if (stopped && m.dy() > 0.0D && m.dy() <= m.step) {
            y = 0.0D;
        }
        return Math.sqrt(x * x + y * y + z * z);
    }

    /** A nautilus at the water's edge, in it or on land: no farther than either takes it. */
    private double farthest(VehicleMove m, int at, double drag, boolean stopped) {
        double keys = FreePhysics.NAUTILUS_SPEED * m.speed;
        double dx = m.x - m.fromX;
        double dz = m.z - m.fromZ;
        double mx = m.motions[at];
        double mz = m.motions[at + 2];
        double far = Math.sqrt(dx * dx + dz * dz) - Math.sqrt(mx * mx + mz * mz) * drag - keys;
        double up = Math.max(0.0D, m.motions[at + 1]) + keys;
        return Math.max(far, m.dy() - (stopped ? Math.max(m.step, up) : up));
    }

    /** Whether a nautilus certainly was in still water when the tick began, and the one before it, which left its drag. */
    private static boolean swam(VehicleMove m, VehicleWorld world) {
        double y = m.fromY + m.height / 2.0D;
        return !m.putBack && water(world, m.fromX, y, m.fromZ)
                && water(world, m.fromX - m.motions[0], y - m.motions[1], m.fromZ - m.motions[2]);
    }

    private static boolean water(VehicleWorld world, double x, double y, double z) {
        return world.look(x, y, z, x, y, z) == VehicleWorld.WATER;
    }

    /** What is around this move and the one before it. */
    private static int around(VehicleMove m, VehicleWorld world) {
        double half = m.width / 2.0D + SIDE;
        double x = m.fromX - m.motions[0];
        double y = m.fromY - m.motions[1];
        double z = m.fromZ - m.motions[2];
        return world.look(least(x, m.fromX, m.x) - half, least(y, m.fromY, m.y) - VehicleJudge.BELOW,
                least(z, m.fromZ, m.z) - half, most(x, m.fromX, m.x) + half, most(y, m.fromY, m.y) + m.height + SIDE,
                most(z, m.fromZ, m.z) + half);
    }

    private static double least(double a, double b, double c) {
        return Math.min(a, Math.min(b, c));
    }

    private static double most(double a, double b, double c) {
        return Math.max(a, Math.max(b, c));
    }
}
