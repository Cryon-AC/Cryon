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
}
