package com.rajozost.anticheat.core.check.wall;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WallGeometry#prove} with a reused {@link WallGeometry.Scratch} gives exactly the proof of the earlier version,
 * which cloned every split ({@link #reference}, kept here verbatim): same parts bit for bit, same codes, same order,
 * same failures, and the blocker sees the same parts in the same order.
 */
class WallGeometryScratchTest {

    @Test
    void reusedScratchMatchesTheCloningVersion() {
        Random rnd = new Random(20261220L);
        WallGeometry.Scratch scratch = new WallGeometry.Scratch();
        int proven = 0;
        int failed = 0;
        for (int i = 0; i < 20_000; i++) {
            double[] eye = box(rnd, 0.2D);
            double[] target = box(rnd, 0.3D + rnd.nextDouble() * 2.0D);
            long salt = rnd.nextLong();
            int rate = 1 + rnd.nextInt(6);
            boolean grid = rnd.nextBoolean();
            StringBuilder seenA = new StringBuilder();
            StringBuilder seenB = new StringBuilder();
            WallGeometry.Proof a = reference(eye, target, blocker(salt, rate, seenA), grid);
            WallGeometry.Proof b = WallGeometry.prove(eye, target, blocker(salt, rate, seenB), grid, scratch);
            assertEquals(seenA.toString(), seenB.toString(), "blocker calls, case " + i);
            assertEquals(a == null ? WallGeometry.NONE : a.codes[0],
                    WallGeometry.firstCode(eye, target, blocker(salt, rate, new StringBuilder()), grid, scratch),
                    "first code, case " + i);
            if (a == null) {
                assertNull(b, "case " + i);
                failed++;
                continue;
            }
            proven++;
            assertEquals(a.size, b.size, "case " + i);
            for (int p = 0; p < a.size; p++) {
                assertArrayEquals(a.parts[p], b.parts[p], 0.0D, "case " + i + " part " + p);
                assertEquals(a.codes[p], b.codes[p]);
            }
        }
        assertTrue(proven > 1_000 && failed > 1_000, proven + " proven, " + failed + " failed");
    }

    private static double[] box(Random rnd, double size) {
        double x = rnd.nextDouble() * 6.0D - 3.0D;
        double y = rnd.nextDouble() * 3.0D;
        double z = rnd.nextDouble() * 6.0D - 3.0D;
        return new double[] {x, y, z, x + size * (0.5D + rnd.nextDouble()), y + size * 2.0D, z + size};
    }

    /** Blocks a part depending on its numbers only, so both versions see the same answers for the same parts. */
    private static WallGeometry.Blocker blocker(long salt, int rate, StringBuilder seen) {
        return (eye, part) -> {
            long h = salt;
            for (double d : part) {
                h = h * 31L + Double.doubleToLongBits(d);
                seen.append(Double.doubleToLongBits(d)).append(',');
            }
            seen.append(';');
            h ^= h >>> 29;
            return Math.floorMod(h, rate) == 0 ? h & 0xFFFFL : WallGeometry.NONE;
        };
    }

    // ---- the version before the scratch (2026-12-20), unchanged ------------------------------------------------

    private static WallGeometry.Proof reference(double[] eye, double[] target, WallGeometry.Blocker blocker,
                                                boolean grid) {
        WallGeometry.Proof proof = new WallGeometry.Proof();
        int[] tries = {0};
        return reference(eye, target, blocker, grid, proof, tries) ? proof : null;
    }

    private static boolean reference(double[] eye, double[] part, WallGeometry.Blocker blocker, boolean grid,
                                     WallGeometry.Proof proof, int[] tries) {
        if (tries[0]++ >= WallGeometry.MAX_TRIES) {
            return false;
        }
        long code = blocker.block(eye, part);
        if (code != WallGeometry.NONE) {
            proof.add(part, code);
            return true;
        }
        int axis = 0;
        for (int a = 1; a < 3; a++) {
            if (part[a + 3] - part[a] > part[axis + 3] - part[axis]) {
                axis = a;
            }
        }
        double min = part[axis];
        double max = part[axis + 3];
        if (max - min < 2.0D * WallGeometry.MIN_PART) {
            return false;
        }
        double at = (min + max) * 0.5D;
        if (grid) {
            double whole = Math.rint(at);
            if (whole - min < WallGeometry.MIN_PART || max - whole < WallGeometry.MIN_PART) {
                whole = whole < at ? whole + 1.0D : whole - 1.0D;
            }
            if (whole - min >= WallGeometry.MIN_PART && max - whole >= WallGeometry.MIN_PART) {
                at = whole;
            }
        }
        double[] low = part.clone();
        low[axis + 3] = at;
        double[] high = part.clone();
        high[axis] = at;
        return reference(eye, low, blocker, grid, proof, tries) && reference(eye, high, blocker, grid, proof, tries);
    }
}
