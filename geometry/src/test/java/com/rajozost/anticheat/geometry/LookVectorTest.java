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

    /**
     * 1.13+ build the look without the half turn and with the pitch not negated, so the table is read at other indices:
     * the same direction to within the table's step, but not the same doubles. 1.21.11+ index it in double.
     */
    @Test
    void modernFormulasAgreeInDirectionButNotInBits() {
        Random random = new Random(11);
        Vec3 legacy = new Vec3();
        Vec3 modern = new Vec3();
        Vec3 doubled = new Vec3();
        Vec3 exact = new Vec3();
        int formulaDiffers = 0;
        int indexDiffers = 0;
        for (int i = 0; i < 20_000; i++) {
            float yaw = random.nextFloat() * 720F - 360F;
            float pitch = random.nextFloat() * 180F - 90F;
            LookVector.variant(LookVector.FORMULA_LEGACY, 0, yaw, pitch, legacy);
            LookVector.variant(LookVector.FORMULA_MODERN, 0, yaw, pitch, modern);
            LookVector.variant(LookVector.FORMULA_DOUBLE_INDEX, 0, yaw, pitch, doubled);
            LookVector.exact(yaw, pitch, exact);
            assertTrue(angle(modern, exact) < 3.0e-4, yaw + " " + pitch);
            assertTrue(angle(doubled, exact) < 3.0e-4, yaw + " " + pitch);
            if (legacy.x != modern.x || legacy.y != modern.y || legacy.z != modern.z) {
                formulaDiffers++;
            }
            if (doubled.x != modern.x || doubled.y != modern.y || doubled.z != modern.z) {
                indexDiffers++;
            }
        }
        assertTrue(formulaDiffers > 1000, "legacy and modern formula differ: " + formulaDiffers);
        assertTrue(indexDiffers > 0, "float and double table index differ: " + indexDiffers);
    }

    /** From 1.21.11 on the newer Fast Math table is indexed in double as well: now and then the entry beside it. */
    @Test
    void theNewerFastMathTableIsIndexedInDoubleToo() {
        Random random = new Random(13);
        int differs = 0;
        for (int i = 0; i < 200_000; i++) {
            float angle = random.nextFloat() * 300F - 150F;
            float sin = LookVector.sin(LookVector.FORMULA_DOUBLE_INDEX, 3, angle);
            assertEquals(ModernFastMath.sin(((int) (angle * 651.8986511230469D) + 0.5F) / 651.8986F), sin, 1.6e-3F);
            assertEquals(LookVector.sin(LookVector.FORMULA_NEAREST_INDEX, 3, angle), sin);
            differs += sin != LookVector.sin(LookVector.FORMULA_MODERN, 3, angle) ? 1 : 0;
        }
        assertTrue(differs > 50 && differs < 2_000, "float and double table index differ: " + differs);
    }

    /** 26.4+: the nearest entry, twice as close to the exact look, and straight down has no sideways part. */
    @Test
    void nearestIndexIsCloserToTheExactLook() {
        Random random = new Random(12);
        Vec3 nearest = new Vec3();
        Vec3 exact = new Vec3();
        for (int i = 0; i < 20_000; i++) {
            float yaw = random.nextFloat() * 720F - 360F;
            float pitch = random.nextFloat() * 180F - 90F;
            LookVector.variant(LookVector.FORMULA_NEAREST_INDEX, 0, yaw, pitch, nearest);
            assertTrue(angle(nearest, LookVector.exact(yaw, pitch, exact)) < 7.5e-5, yaw + " " + pitch);
        }
        LookVector.variant(LookVector.FORMULA_NEAREST_INDEX, 0, 37.0F, 90.0F, nearest);
        assertEquals(0.0D, Math.abs(nearest.x));
        assertEquals(-1.0D, nearest.y);
        assertEquals(0.0D, Math.abs(nearest.z));
    }

    /** The 1.13+ formula by hand: x = sin(-yaw) cos(pitch), y = -sin(pitch), z = cos(-yaw) cos(pitch). */
    @Test
    void modernFormulaIsCalculateViewVector() {
        Vec3 v = new Vec3();
        float yaw = 37.25F;
        float pitch = -12.5F;
        float x = pitch * 0.017453292F;
        float y = -yaw * 0.017453292F;
        LookVector.variant(LookVector.FORMULA_MODERN, 0, yaw, pitch, v);
        assertEquals((double) (VanillaMath.sin(y) * VanillaMath.cos(x)), v.x);
        assertEquals((double) -VanillaMath.sin(x), v.y);
        assertEquals((double) (VanillaMath.cos(y) * VanillaMath.cos(x)), v.z);
        LookVector.variant(LookVector.FORMULA_MODERN, 0, 0F, 0F, v);
        assertEquals(1.0, v.z, 1e-4);
        LookVector.variant(LookVector.FORMULA_MODERN, 0, 90F, 0F, v);
        assertEquals(-1.0, v.x, 1e-4);
        LookVector.variant(LookVector.FORMULA_MODERN, 0, 0F, 90F, v);
        assertEquals(-1.0, v.y, 1e-4);
    }
}
