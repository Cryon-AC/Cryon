package com.rajozost.anticheat.geometry;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LookVectorTest {

    @Test
    void cardinalDirectionsMatchMinecraftConventions() {
        Vec3 v = new Vec3();
        // yaw 0 faces +Z (south), yaw 90 faces -X (west), pitch 90 faces down.
        LookVector.vanilla(0F, 0F, v);
        assertEquals(1.0, v.z, 1e-4);
        LookVector.vanilla(90F, 0F, v);
        assertEquals(-1.0, v.x, 1e-4);
        LookVector.vanilla(0F, 90F, v);
        assertEquals(-1.0, v.y, 1e-4);
    }

    @Test
    void variantPicksEachTrigImplementation() {
        Random random = new Random(7);
        Vec3 a = new Vec3();
        Vec3 b = new Vec3();
        for (int i = 0; i < 1000; i++) {
            float yaw = random.nextFloat() * 720F - 360F;
            float pitch = random.nextFloat() * 180F - 90F;
            LookVector.variant(0, yaw, pitch, a);
            LookVector.vanilla(yaw, pitch, b);
            assertTrue(a.x == b.x && a.y == b.y && a.z == b.z);
            LookVector.variant(1, yaw, pitch, a);
            LookVector.fastMath(yaw, pitch, b);
            assertTrue(a.x == b.x && a.y == b.y && a.z == b.z);
            LookVector.variant(2, yaw, pitch, a);
            LookVector.precise(yaw, pitch, b);
            assertTrue(a.x == b.x && a.y == b.y && a.z == b.z);
            LookVector.variant(3, yaw, pitch, a);
            LookVector.modernFastMath(yaw, pitch, b);
            assertTrue(a.x == b.x && a.y == b.y && a.z == b.z);
        }
        assertEquals(4, LookVector.TRIG_VARIANTS);
    }

    /** Lunar's table is its own look vector: none of the other three comes within 1e-4 rad of it everywhere. */
    @Test
    void modernFastMathIsNotCoveredByTheOtherTables() {
        Vec3 m = new Vec3();
        Vec3 o = new Vec3();
        double worst = 0.0D;
        for (float yaw = -180F; yaw < 180F; yaw += 0.37F) {
            for (float pitch = -89F; pitch < 89F; pitch += 0.53F) {
                LookVector.modernFastMath(yaw, pitch, m);
                double nearest = Double.POSITIVE_INFINITY;
                for (int t = 0; t < 3; t++) {
                    LookVector.variant(t, yaw, pitch, o);
                    double dot = (m.x * o.x + m.y * o.y + m.z * o.z)
                            / Math.sqrt((m.x * m.x + m.y * m.y + m.z * m.z) * (o.x * o.x + o.y * o.y + o.z * o.z));
                    nearest = Math.min(nearest, Math.acos(Math.min(1.0D, dot)));
                }
                worst = Math.max(worst, nearest);
            }
        }
        assertTrue(worst > 1.0e-4D, "worst " + worst);
    }

    @Test
    void vanillaTableStaysWithinFastMathToleranceOfExactTrig() {
        Random random = new Random(42);
        Vec3 a = new Vec3();
        Vec3 b = new Vec3();
        double worst = 0;
        for (int i = 0; i < 200_000; i++) {
            float yaw = (random.nextFloat() - 0.5F) * 2000F;
            float pitch = (random.nextFloat() - 0.5F) * 180F;
            LookVector.vanilla(yaw, pitch, a);
            LookVector.exact(yaw, pitch, b);
            double dot = Math.min(1.0, (a.x * b.x + a.y * b.y + a.z * b.z) / (a.length() * b.length()));
            worst = Math.max(worst, Math.acos(dot));
        }
        assertTrue(worst < LookVector.FAST_MATH_TOLERANCE_RAD, "worst angular error " + worst);
    }

    @Test
    void everyTrigVariantIsAUnitVectorNearTheExactOneAndFastMathDiffers() {
        Random random = new Random(7);
        Vec3 exact = new Vec3();
        Vec3 v = new Vec3();
        int fastDiffers = 0;
        double worstFast = 0;
        double worstPrecise = 0;
        for (int i = 0; i < 100_000; i++) {
            float yaw = (random.nextFloat() - 0.5F) * 2000F;
            float pitch = (random.nextFloat() - 0.5F) * 180F;
            LookVector.exact(yaw, pitch, exact);
            LookVector.vanilla(yaw, pitch, v);
            double vx = v.x;
            LookVector.fastMath(yaw, pitch, v);
            if (v.x != vx) {
                fastDiffers++;
            }
            worstFast = Math.max(worstFast, angle(v, exact));
            LookVector.precise(yaw, pitch, v);
            worstPrecise = Math.max(worstPrecise, angle(v, exact));
        }
        // OptiFine's 4096 table truncates toward zero, so a negative angle is off by up to a full step (1.5e-3 rad) per
        // angle, about 3.2e-3 rad together: more than the old 0.005-block slack covered at 3 blocks. Float formula: ulps.
        assertTrue(worstFast < 4e-3, "fast math " + worstFast);
        assertTrue(worstPrecise < 1e-5, "precise " + worstPrecise);
        assertTrue(fastDiffers > 90_000, "fast math is a different table: " + fastDiffers);
    }

    private static double angle(Vec3 a, Vec3 b) {
        double dot = Math.min(1.0, (a.x * b.x + a.y * b.y + a.z * b.z) / (a.length() * b.length()));
        return Math.acos(dot);
    }
}
