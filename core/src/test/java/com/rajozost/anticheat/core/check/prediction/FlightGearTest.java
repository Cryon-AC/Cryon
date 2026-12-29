package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import org.junit.jupiter.api.Test;

/** What the player wears and holds now, for a client that wore and held something else some ticks ago. */
class FlightGearTest {

    private final FlightGear gear = new FlightGear();
    private final ClientTick t = new ClientTick();
    private boolean glider;
    private int riptide;

    private final PredictionWorld world = new PredictionWorld() {
        @Override
        public int state(int x, int y, int z) {
            return 0;
        }

        @Override
        public boolean flying() {
            return false;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public boolean glider() {
            return glider;
        }

        @Override
        public int riptide() {
            return riptide;
        }
    };

    private void tick(long tick, int flags, int draws) {
        gear.load(t, world, tick, flags, draws);
    }

    @Test
    void withoutAnElytraNoGlideStarts() {
        tick(1L, TickQueue.STARTS_GLIDE, 0);
        assertFalse(t.startsGlide);
        glider = true;
        tick(2L, TickQueue.STARTS_GLIDE, 0);
        assertTrue(t.startsGlide);
        tick(3L, 0, 0);
        assertFalse(t.startsGlide);
    }

    @Test
    void anElytraJustTakenOffStillCounts() {
        glider = true;
        tick(1L, 0, 0);
        glider = false;
        tick(20L, TickQueue.STARTS_GLIDE, 0);
        assertTrue(t.startsGlide);
        tick(60L, TickQueue.STARTS_GLIDE, 0);
        assertFalse(t.startsGlide);
    }

    @Test
    void aThrowMayBeOfTheTridentItDrew() {
        riptide = 3;
        tick(1L, 0, TickQueue.DRAWN_STARTS);
        assertEquals(0, t.riptide);
        riptide = 1;
        tick(12L, 0, TickQueue.DRAWN_ENDS);
        assertEquals(1, t.riptide);
        assertEquals(3, t.otherRiptide);
        tick(13L, 0, 0);
        assertEquals(0, t.riptide);
        assertEquals(0, t.otherRiptide);
    }
}
