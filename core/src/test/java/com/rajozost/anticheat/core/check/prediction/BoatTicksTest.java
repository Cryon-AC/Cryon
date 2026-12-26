package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.tracking.Boats;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoatTicksTest {

    private static final class World implements PredictionWorld {
        int known;

        @Override
        public int state(int x, int y, int z) {
            return 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public int depthStrider() {
            return 0;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public void knownBoats(int[] ids, int n) {
            known = n;
        }
    }

    private final Boats boats = new Boats();
    private final BoatTicks ticks = new BoatTicks();
    private final World world = new World();
    private final ClientTick tick = new ClientTick();

    /** {@code n} boats {@code step} blocks apart; then a tick at the last one, and whether an unknown one is met. */
    private boolean atTheLastOf(int n, double step) {
        for (int i = 0; i < n; i++) {
            boats.onSpawn(i + 1, (int) (i * step * 32.0D), 0, 0, 1L);
        }
        for (int i = 0; i < 3; i++) {
            boats.packets(2L);
            boats.tick(false);
        }
        double x = (n - 1) * step;
        ticks.write(0, boats, x, 0.6D, 0.0D);
        ticks.load(0);
        return ticks.meets(tick, world, x - 0.4D, 0.5D, -0.4D, x + 0.4D, 2.5D, 0.4D);
    }

    @Test
    void theNearestOfManyAreKept() {
        assertFalse(atTheLastOf(BoatTicks.PER_TICK + 6, 0.5D));
        assertEquals(BoatTicks.PER_TICK, tick.solids.size());
        assertEquals(BoatTicks.PER_TICK, world.known);
        double x = (BoatTicks.PER_TICK + 5) * 0.5D;
        assertTrue(solidAt(x), "the one the client is on is one of them");
    }

    private boolean solidAt(double x) {
        for (int i = 0; i < tick.solids.size(); i++) {
            if (tick.solids.minX(i) < x - 0.5D && tick.solids.maxX(i) > x + 0.5D) {
                return true;
            }
        }
        return false;
    }

    @Test
    void morePiledUpThanAreKeptAreNotAllKnown() {
        assertTrue(atTheLastOf(BoatTicks.PER_TICK + 1, 0.0D));
    }

    @Test
    void asManyAsAreKeptAreKnown() {
        assertFalse(atTheLastOf(BoatTicks.PER_TICK, 0.0D));
    }
}
