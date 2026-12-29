package com.rajozost.anticheat.core.sim;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModernMoverTest {

    /** {@code piston_head[facing=north,short=false]}: its arm ends a quarter into the next cell. */
    private static final double[] PISTON_HEAD = {0, 0, 0, 1, 1, 0.25, 0.375, 0.375, 0.25, 0.625, 0.625, 1.25};

    @Test
    void theArmOfAPistonHeadStandsInTheCellBeside() {
        ModernMover mover = new ModernMover((x, y, z) -> x == 0 && y == 1 && z == 0 ? PISTON_HEAD : new double[0]);
        mover.place(0.5D, 0.0D, 1.54D); // its box from 1.24 on, at the height of the head
        mover.updatePose(false);
        assertEquals(2, mover.pose());
        mover.place(0.5D, 0.0D, 1.56D);
        mover.updatePose(false);
        assertEquals(0, mover.pose());
    }
}
