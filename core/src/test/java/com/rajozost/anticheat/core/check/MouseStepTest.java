package com.rajozost.anticheat.core.check;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MouseStepTest {

    private final MouseStep mouse = new MouseStep();

    @Test
    void theBoundIsTheSmallestChangeOfTheLastWindows() {
        assertEquals(MouseStep.MAX, mouse.bound(), 0.0D);
        mouse.sample(2, 0.0F, 10.0F, true, 0.5F, 10.25F);
        assertEquals(0.25D, mouse.bound(), 0.0D);
        // Not from a look the server set, at the pitch clamp or at a yaw far from 0.
        mouse.sample(3, 0.0F, 0.0F, false, 0.125F, 0.0F);
        mouse.sample(4, 0.0F, 89.875F, true, 0.0F, 90.0F);
        mouse.sample(5, 4000.0F, 0.0F, true, 4000.125F, 0.0F);
        assertEquals(0.25D, mouse.bound(), 0.0D);
        mouse.sample(600, 0.0F, 0.0F, true, 0.0F, 0.0F);
        assertEquals(0.25D, mouse.bound(), 0.0D);
        mouse.sample(1200, 0.0F, 0.0F, true, 0.0F, 0.0F);
        assertEquals(MouseStep.MAX, mouse.bound(), 0.0D);
    }

    @Test
    void aCommonReturnCountsOnlyWithAnother() {
        double common = MouseStep.RETURN_CHANCE * 2.0D;
        assertEquals(0.0D, mouse.returnWeight(100, common), 0.0D);
        assertEquals(0.0D, mouse.returnWeight(101 + MouseStep.RETURN_PAIR, common), 0.0D);
        assertEquals(2.0D, mouse.returnWeight(1400, common), 0.0D);
        assertEquals(1.0D, mouse.returnWeight(1500, common), 0.0D);
        assertEquals(0.0D, mouse.returnWeight(4000, common), 0.0D);
    }

    @Test
    void aRareReturnCountsAtOnce() {
        assertEquals(1.0D, mouse.returnWeight(100, MouseStep.RETURN_CHANCE), 0.0D);
        assertEquals(1.0D, mouse.returnWeight(200, 1.0D), 0.0D);
    }
}
