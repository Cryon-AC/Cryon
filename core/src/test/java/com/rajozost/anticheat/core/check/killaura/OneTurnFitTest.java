package com.rajozost.anticheat.core.check.killaura;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link OneTurnFit}: turns made at once always leave a step, in double and in float; turns made in parts do not. */
class OneTurnFitTest {

    private static final int TURNS = 20_000;

    /** {@code count} whole steps in {@code parts} parts, each rounded: 1.13-1.16.5 in double, 1.17+ in float. */
    private static float turn(float yaw, int count, int parts, double factor, boolean inFloat) {
        for (int p = 0; p < parts; p++) {
            int n = count * (p + 1) / parts - count * p / parts;
            yaw = inFloat ? yaw + (float) (n * factor) * 0.15F : (float) ((double) yaw + n * factor * 0.15D);
        }
        return yaw;
    }

    /** Share of the turns that fit a step the turns before them left. */
    private static double fitting(int parts, double factor, boolean inFloat, long seed) {
        Random rnd = new Random(seed);
        OneTurnFit fit = new OneTurnFit();
        double step = factor * 0.15D;
        int fits = 0;
        float yaw = 0.0F;
        for (int i = 0; i < TURNS; i++) {
            int count = (2 + rnd.nextInt(60)) * (yaw > 170.0F ? -1 : yaw < -170.0F ? 1 : rnd.nextBoolean() ? 1 : -1);
            float to = turn(yaw, count, Math.min(parts, Math.abs(count)), factor, inFloat);
            // The learnt step is off by up to its own error.
            fits += fit.turn(yaw, to, count, step + 3.0E-6D, 1.0E-5D) == OneTurnFit.FITS ? 1 : 0;
            yaw = to;
        }
        return (double) fits / (TURNS - OneTurnFit.LEARN_TURNS);
    }

    @ParameterizedTest(name = "in float: {0}")
    @ValueSource(booleans = {false, true})
    void turnsMadeAtOnceLeaveAStep(boolean inFloat) {
        for (double sensitivity : new double[]{0.1D, 0.37123D, 0.5D, 0.81D, 1.0D}) {
            double d = sensitivity * (double) 0.6F + (double) 0.2F;
            assertEquals(1.0D, fitting(1, d * d * d * 8.0D, inFloat, 5L), "sensitivity " + sensitivity);
        }
    }

    @ParameterizedTest(name = "in float: {0}")
    @ValueSource(booleans = {false, true})
    void turnsMadeInPartsDoNot(boolean inFloat) {
        for (double sensitivity : new double[]{0.1D, 0.37123D, 0.81D}) {
            double d = sensitivity * (double) 0.6F + (double) 0.2F;
            for (int parts : new int[]{3, 8, 40}) {
                double share = fitting(parts, d * d * d * 8.0D, inFloat, 6L);
                assertTrue(share < 0.8D, "sensitivity " + sensitivity + ", " + parts + " parts: " + share);
            }
        }
    }
}
