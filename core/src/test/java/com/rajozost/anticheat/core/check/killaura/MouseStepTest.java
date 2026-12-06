package com.rajozost.anticheat.core.check.killaura;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MouseStepTest {

    private final Random rnd = new Random(7);

    private static float f1(float sensitivity) {
        float f = sensitivity * 0.6F + 0.2F;
        return f * f * f * 8.0F;
    }

    /**
     * One tick of 1.8.9 mouse movement from {@code pitch}: a few frames, each turning by a whole number of counts
     * ({@code Entity.setAngles}, rounded to float in every frame).
     */
    private double tickDelta(float sensitivity, float pitch) {
        float f1 = f1(sensitivity);
        float p = pitch;
        int frames = 1 + rnd.nextInt(5);
        for (int i = 0; i < frames; i++) {
            int counts = rnd.nextInt(21) - 10;
            p = (float) ((double) p - (double) ((float) counts * f1) * 0.15D);
        }
        return (double) p - (double) pitch;
    }

    private void feed(MouseStep mouse, float sensitivity, int samples) {
        int added = 0;
        while (added < samples) {
            double d = tickDelta(sensitivity, (float) (rnd.nextDouble() * 120.0D - 60.0D));
            if (Math.abs(d) > 2.0D * MouseStep.PITCH_TOLERANCE) {
                mouse.add(Math.abs(d));
                mouse.update();
                added++;
            }
        }
    }

    @Test
    void learnsTheStepOfAnySensitivity() {
        for (float sensitivity : new float[]{0.0F, 0.137F, 0.5F, 0.83F, 1.0F}) {
            MouseStep mouse = new MouseStep();
            feed(mouse, sensitivity, MouseStep.CAPACITY);
            double expected = 0.15D * f1(sensitivity);
            assertTrue(mouse.known(), "sensitivity " + sensitivity);
            // Float rounding of the pitch in every frame limits the estimate to about a millionth of a degree.
            assertEquals(expected, mouse.step(), 1e-6D, "sensitivity " + sensitivity);
            assertEquals(0, mouse.changes());
        }
    }

    @Test
    void unknownUntilEnoughSamples() {
        MouseStep mouse = new MouseStep();
        feed(mouse, 0.5F, MouseStep.MIN_SAMPLES - 1);
        assertFalse(mouse.known());
    }

    @Test
    void sensitivityChangeReplacesTheStep() {
        MouseStep mouse = new MouseStep();
        feed(mouse, 0.5F, MouseStep.CAPACITY);
        feed(mouse, 0.8F, MouseStep.CAPACITY);
        assertEquals(0.15D * f1(0.8F), mouse.step(), 1e-6D);
        assertEquals(1, mouse.changes());
    }

    @Test
    void keepsTheStepWhileTheCameraIsSmoothed() {
        MouseStep mouse = new MouseStep();
        feed(mouse, 0.5F, MouseStep.CAPACITY);
        for (int i = 0; i < MouseStep.CAPACITY; i++) {
            mouse.add(0.001D + rnd.nextDouble() * 3.0D);
            mouse.update();
        }
        assertEquals(0.15D, mouse.step(), 1e-6D);
        assertEquals(0, mouse.changes());
    }

    @Test
    void commonStepAcceptsWholeStepsOfAnySensitivity() {
        for (float sensitivity : new float[]{0.0F, 0.25F, 0.5F, 1.0F}) {
            double[] values = new double[8];
            double[] rounding = new double[8];
            for (int i = 0; i < values.length; i++) {
                double d;
                do {
                    d = Math.abs(tickDelta(sensitivity, (float) (rnd.nextDouble() * 120.0D - 60.0D)));
                } while (d <= MouseStep.PITCH_TOLERANCE);
                values[i] = d;
                rounding[i] = MouseStep.PITCH_TOLERANCE;
            }
            assertTrue(MouseStep.commonStep(values, rounding, values.length), "sensitivity " + sensitivity);
        }
    }

    @Test
    void commonStepRejectsComputedAngles() {
        int accepted = 0;
        for (int run = 0; run < 200; run++) {
            double[] values = new double[8];
            double[] rounding = new double[8];
            for (int i = 0; i < values.length; i++) {
                values[i] = 0.05D + rnd.nextDouble() * 4.0D;
                rounding[i] = MouseStep.PITCH_TOLERANCE;
            }
            if (MouseStep.commonStep(values, rounding, values.length)) {
                accepted++;
            }
        }
        assertEquals(0, accepted, "random angles taken for mouse steps");
    }

    /** Review 2026-12-06 (C1): one single-step change among multiples must not lock the estimate onto twice the step. */
    @Test
    void oneSingleStepSampleKeepsTheRealStep() {
        MouseStep mouse = new MouseStep();
        for (int i = 0; i < 15; i++) {
            mouse.add(0.30D);
        }
        for (int i = 0; i < 8; i++) {
            mouse.add(0.45D);
            mouse.add(0.60D);
        }
        mouse.add(0.15D);
        mouse.update();
        assertEquals(0.15D, mouse.step(), 3e-4D);
    }

    /** A stray fraction of the step that is not itself a sample (a zoom) still leaves the larger step. */
    @Test
    void strayFractionDoesNotShrinkTheStep() {
        MouseStep mouse = new MouseStep();
        for (int i = 0; i < 31; i++) {
            mouse.add(0.15D * (1 + i % 4));
        }
        mouse.add(0.0412D);
        mouse.update();
        assertEquals(0.15D, mouse.step(), 3e-4D);
    }
}
