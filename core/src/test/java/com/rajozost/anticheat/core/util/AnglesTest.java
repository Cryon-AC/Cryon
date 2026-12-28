package com.rajozost.anticheat.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AnglesTest {

    @Test
    void distanceWrapsYaw() {
        assertEquals(2F, Angles.distance(179F, 0F, -179F, 0F), 1e-4);
        assertEquals(30F, Angles.distance(0F, 30F, 10F, 0F), 1e-4);
    }
}
