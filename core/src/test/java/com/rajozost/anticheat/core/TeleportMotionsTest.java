package com.rajozost.anticheat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** What a teleport leaves of the client's motion, before 1.21.2 and since. */
class TeleportMotionsTest {

    private static final int X = 0x01;
    private static final int Y = 0x02;
    private static final int LOOK = PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;
    private static final int KEEP_X = 1 << 5;
    private static final int KEEP_ALL = 7 << 5;
    private static final int TURN = 1 << 8;

    private final TeleportMotions motions = new TeleportMotions(4);

    /** The answer to one teleport that was the only one. */
    private int answered(boolean own, int flags, float yaw, double vx, double vy, double vz) {
        motions.put(0, own, false, flags, yaw, 0.0F, vx, vy, vz);
        return motions.answered();
    }

    private void leaves(double x, double y, double z) {
        assertEquals(x, motions.x());
        assertEquals(y, motions.y());
        assertEquals(z, motions.z());
    }

    @Test
    void anOlderServersTeleportStopsTheAxesItSetsAndKeepsTheOthers() {
        assertEquals(X | Y, answered(false, X | Y, 90.0F, 0.0D, 0.0D, 0.0D));
        leaves(0.0D, 0.0D, 0.0D);
        assertFalse(motions.unsure());
    }

    @Test
    void sinceThenItsFlagsAndItsMotionSayWhatTheClientHas() {
        assertEquals(0, answered(true, X | Y, 0.0F, 0.1D, 0.42D, -0.2D));
        leaves(0.1D, 0.42D, -0.2D);
        assertEquals(X, answered(true, KEEP_X, 0.0F, 0.0D, 0.3D, 0.0D));
        leaves(0.1D, 0.3D, 0.0D);
        assertFalse(motions.unsure());
        motions.endTick();
        leaves(0.0D, 0.0D, 0.0D);
    }

    @Test
    void whatItAddsToOrTurnsIsNotKnownUntilATeleportSetsIt() {
        answered(true, KEEP_ALL, 0.0F, 0.0D, 0.5D, 0.0D);
        assertTrue(motions.unsure());
        answered(true, KEEP_X, 0.0F, 0.0D, 0.0D, 0.0D);
        assertTrue(motions.unsure(), "x is still the one from before");
        answered(true, 0, 0.0F, 0.0D, 0.0D, 0.0D);
        assertFalse(motions.unsure());
        answered(true, KEEP_ALL | TURN, 90.0F, 0.0D, 0.0D, 0.0D);
        assertTrue(motions.unsure());
        motions.endTick();
        answered(true, KEEP_ALL | TURN | LOOK, 0.0F, 0.0D, 0.0D, 0.0D);
        assertFalse(motions.unsure(), "a turn by nothing");
    }

    @Test
    void theNextTeleportMovesUp() {
        motions.put(0, true, false, 0, 0.0F, 0.0F, 1.0D, 0.0D, 0.0D);
        motions.put(1, true, false, KEEP_X, 0.0F, 0.0F, 0.0D, 2.0D, 0.0D);
        motions.answered();
        motions.removeFirst(2);
        assertEquals(X, motions.answered());
        leaves(1.0D, 2.0D, 0.0D);
    }
}
