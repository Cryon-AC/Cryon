package com.rajozost.anticheat.core.check.wall;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BeamGeometryTest {

    private final Set<Long> solid = new HashSet<>();
    private final BlockView view = (x, y, z, acked) -> solid.contains(key(x, y, z));

    private static long key(int x, int y, int z) {
        return ((long) x & 0x1FFFFF) << 42 | ((long) y & 0x1FFFFF) << 21 | ((long) z & 0x1FFFFF);
    }

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    solid.add(key(x, y, z));
                }
            }
        }
    }

    /** Eye points of a player standing at (x, y, z), with the omitted-position slack. */
    private static double[] eye(double x, double y, double z) {
        double s = 0.035D;
        return new double[]{x - s, y + 1.62D - s, z - s, x + s, y + 1.62D + s, z + s};
    }

    private static double[] player(double x, double y, double z) {
        return new double[]{x - 0.4, y - 0.1, z - 0.4, x + 0.4, y + 1.9, z + 0.4};
    }

    /** Unit direction from the eye box's centre to (x, y, z). */
    private static double[] aim(double[] eye, double x, double y, double z) {
        double dx = x - (eye[0] + eye[3]) * 0.5D;
        double dy = y - (eye[1] + eye[4]) * 0.5D;
        double dz = z - (eye[2] + eye[5]) * 0.5D;
        double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return new double[]{dx / l, dy / l, dz / l};
    }

    private WallGeometry.Proof prove(double[] eye, double[] target, double[] dir) {
        return WallGeometry.prove(eye, target, (e, part) -> BeamGeometry.blockingPlane(e, part, dir, view, 0L), true,
                new WallGeometry.Scratch());
    }

    private WallGeometry.Proof proveAll(double[] eye, double[] target) {
        return WallGeometry.prove(eye, target, (e, part) -> WallGeometry.blockingPlane(e, part, view, 0L), true,
                new WallGeometry.Scratch());
    }

    /** the owner's wall (2026-10-26): stone x -26..-24 at z = -1 and x = -25 at z = 0, y 60..62, on a floor. */
    private void ownerWall() {
        fill(-26, 60, -1, -24, 62, -1);
        fill(-25, 60, 0, -25, 62, 0);
        fill(-30, 55, -5, -20, 59, 5);
    }

    /** Bounded layers per axis, as WallGeometry's: a far claimed eye costs no more than a near one. */
    @Test
    void farEyesCostBoundedWork() {
        double[] target = {-0.4, 63.9, -0.4, 0.4, 65.9, 0.4};
        for (double far : new double[]{1.0e4, 2.9e7, -2.9e7, 1.0e300, -1.0e300}) {
            long[] calls = new long[1];
            double[] eye = {far, 65.6, 0.0, far + 0.002, 65.62, 0.002};
            double[] dir = {far > 0 ? -1.0D : 1.0D, 0.0D, 0.0D};
            org.junit.jupiter.api.Assertions.assertEquals(WallGeometry.NONE,
                    BeamGeometry.blockingPlane(eye, target, dir, (x, y, z, acked) -> {
                        calls[0]++;
                        return false;
                    }, 0L));
            org.junit.jupiter.api.Assertions.assertTrue(calls[0] < 100_000, far + ": " + calls[0] + " lookups");
        }
    }

    @Test
    void aimingDownThroughTheWallTopIsProven() {
        ownerWall();
        // Standing on the wall, the target below on the other side: a sliver of it shows past the wall's edge, so
        // WallA cannot prove it, but a look at its body goes through the stone.
        double[] eye = eye(-24.527, 63, -0.325);
        double[] target = player(-24.3125, 60, -1.3125);
        assertNull(proveAll(eye, target));
        WallGeometry.Proof proof = prove(eye, target, aim(eye, -24.3125, 61, -1.3125));
        assertNotNull(proof);
        assertTrue(BeamGeometry.holds(eye, proof, aim(eye, -24.3125, 61, -1.3125), view, 0L));
    }

    @Test
    void aimingPastTheWallEdgeIsNotProven() {
        ownerWall();
        double[] eye = eye(-24.527, 63, -0.325);
        double[] target = player(-24.3125, 60, -1.3125);
        // The visible sliver: the top of the target beyond the wall's edge.
        assertNull(prove(eye, target, aim(eye, -24.3, 61.8, -1.6)));
    }

    @Test
    void aimingUpThroughACeilingIsProvenAndPastItsEdgeIsNot() {
        // A ceiling x 0..2, z -2..2 at y = 66; the attacker below it, the target standing on it.
        fill(0, 66, -2, 2, 66, 2);
        double[] eye = eye(1.5, 64, 0.5);
        double[] target = player(2.5, 67, 0.5);
        assertNotNull(prove(eye, target, aim(eye, 2.5, 67.5, 0.5)));
        // From near the ceiling's edge, at a target beside it: the look passes the edge (x = 3) below y = 66.
        double[] near = eye(2.8, 64, 0.5);
        double[] edge = player(4.3, 66.1, 0.5);
        assertNull(prove(near, edge, aim(near, 4.3, 67.5, 0.5)));
    }

    @Test
    void aBlockChangeOpensTheProof() {
        fill(2, 63, -1, 2, 66, 1);
        double[] eye = eye(0.5, 64, 0.5);
        double[] target = player(4.5, 64, 0.5);
        double[] dir = aim(eye, 4.5, 65, 0.5);
        WallGeometry.Proof proof = prove(eye, target, dir);
        assertNotNull(proof);
        solid.remove(key(2, 65, 0));
        assertTrue(!BeamGeometry.holds(eye, proof, dir, view, 0L));
    }

    /**
     * Soundness: on random rubble, every proof found for a direction must hold for sampled rays along it (each ray
     * from an eye point that enters the target box enters a solid block first).
     */
    @Test
    void randomRubbleProofsHoldForSampledRays() {
        Random random = new Random(189L);
        int proven = 0;
        int hitting = 0;
        for (int round = 0; round < 3000; round++) {
            solid.clear();
            double density = 0.3D + random.nextDouble() * 0.7D;
            for (int x = 1; x <= 3; x++) {
                for (int y = 61; y <= 69; y++) {
                    for (int z = -3; z <= 5; z++) {
                        if (random.nextDouble() < density) {
                            solid.add(key(x, y, z));
                        }
                    }
                }
            }
            double[] eye = eye(0.5 + random.nextDouble() * 0.4D, 64 + (random.nextDouble() - 0.5D) * 2.0D,
                    0.5 + random.nextDouble() * 0.4D);
            double[] target = player(4.2 + random.nextDouble() * 1.3D, 62.5D + random.nextDouble() * 3.0D,
                    -1.0D + random.nextDouble() * 3.0D);
            double[] dir = aim(eye, target[0] + random.nextDouble() * (target[3] - target[0]),
                    target[1] + random.nextDouble() * (target[4] - target[1]),
                    target[2] + random.nextDouble() * (target[5] - target[2]));
            WallGeometry.Proof proof = prove(eye, target, dir);
            if (proof == null) {
                continue;
            }
            proven++;
            for (int sample = 0; sample < 400; sample++) {
                double[] e = new double[3];
                for (int a = 0; a < 3; a++) {
                    double u = sample < 8 ? ((sample >> a) & 1) : random.nextDouble();
                    e[a] = eye[a] + u * (eye[a + 3] - eye[a]);
                }
                double entry = entry(e, dir, target);
                if (entry == Double.POSITIVE_INFINITY) {
                    continue;
                }
                hitting++;
                assertTrue(blockBefore(e, dir, entry), "round " + round + " sample " + sample);
            }
        }
        System.out.println("beam rubble: proven " + proven + ", hitting rays checked " + hitting);
        assertTrue(proven > 300, "proven " + proven);
    }

    /** Distance along the ray where it enters {@code box}, or infinity if it misses. */
    private static double entry(double[] e, double[] d, double[] box) {
        double t0 = 0.0D;
        double t1 = Double.POSITIVE_INFINITY;
        for (int a = 0; a < 3; a++) {
            if (d[a] == 0.0D) {
                if (e[a] < box[a] || e[a] > box[a + 3]) {
                    return Double.POSITIVE_INFINITY;
                }
            } else {
                double ta = (box[a] - e[a]) / d[a];
                double tb = (box[a + 3] - e[a]) / d[a];
                t0 = Math.max(t0, Math.min(ta, tb));
                t1 = Math.min(t1, Math.max(ta, tb));
            }
        }
        return t0 <= t1 ? t0 : Double.POSITIVE_INFINITY;
    }

    /** True if the ray enters a solid block at or before distance {@code limit}. */
    private boolean blockBefore(double[] e, double[] d, double limit) {
        for (Long k : solid) {
            int bx = (int) (k >> 42 << 43 >> 43);
            int by = (int) ((k >> 21 & 0x1FFFFF) << 43 >> 43);
            int bz = (int) ((k & 0x1FFFFF) << 43 >> 43);
            double t = entry(e, d, new double[]{bx, by, bz, bx + 1, by + 1, bz + 1});
            if (t <= limit) {
                return true;
            }
        }
        return false;
    }
}
