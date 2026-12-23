package com.rajozost.anticheat.core.movement;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link ServerBlocks#between}: whether the server's player can get from one place to the other. */
class ServerBlocksTest {

    private static final int STONE = 1 << 4;
    private static final int SLAB = 44 << 4;
    private static final int PANE = 102 << 4;

    private final Map<String, Integer> blocks = new HashMap<>();
    private final PredictionWorld world = new PredictionWorld() {
        @Override
        public int state(int x, int y, int z) {
            Integer s = blocks.get(x + " " + y + " " + z);
            return s != null ? s : y < 0 ? STONE : 0;
        }

        @Override
        public int serverState(int x, int y, int z) {
            return state(x, y, z);
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    };
    private final ServerBlocks server = new ServerBlocks();

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1, int state) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    blocks.put(x + " " + y + " " + z, state);
                }
            }
        }
    }

    private boolean between(double x0, double y0, double z0, double x1, double y1, double z1) {
        boolean way = server.between(world, x0, y0, z0, x1, y1, z1);
        assertTrue(way == server.between(world, x1, y1, z1, x0, y0, z0), "the same both ways");
        return way;
    }

    @Test
    void openGroundIsFree() {
        assertFalse(between(0.5, 0, 0.5, 9.3, 0, -4.2));
        assertFalse(between(0.5, 0, 0.5, 0.5, 0, 0.5));
        assertFalse(between(0.5, 0, 0.5, 3.5, 5, 0.5));
    }

    @Test
    void aWallIsInTheWayAndSoIsAPane() {
        fill(3, 0, -5, 3, 2, 5, STONE);
        assertTrue(between(2.7, 0, 0.5, 4.3, 0, 0.5));
        assertFalse(between(2.7, 0, 0.5, 0.5, 0, 2.5));
        // Along it, touching it.
        assertFalse(between(2.7, 0, -4.5, 2.7, 0, 4.5));
        blocks.clear();
        fill(3, 0, -5, 3, 2, 5, PANE);
        assertTrue(between(3.13, 0, 0.5, 3.87, 0, 0.5));
    }

    @Test
    void aFloorIsInTheWayDown() {
        fill(-5, 4, -5, 5, 4, 5, STONE);
        assertTrue(between(0.5, 5, 0.5, 0.5, 2.2, 0.5));
        // Off its edge and down beside it.
        assertFalse(between(5.5, 5, 0.5, 6.31, 1.5, 0.5));
    }

    @Test
    void stepsAndCornersAreNot() {
        fill(3, 0, -5, 9, 0, 5, SLAB);
        assertFalse(between(2.0, 0, 0.5, 4.5, 0.5, 0.5));
        blocks.clear();
        // Onto a block: up beside it, then across.
        fill(3, 0, -5, 9, 0, 5, STONE);
        assertFalse(between(2.6, 0, 0.5, 4.5, 1.0, 0.5));
    }

    @Test
    void notKnownCountsAsAWall() {
        fill(3, 0, 0, 3, 0, 0, BlockStates.UNKNOWN);
        assertTrue(between(2.0, 0, 0.5, 4.5, 0, 0.5));
        blocks.clear();
        assertTrue(between(0.5, 0, 0.5, 17.0, 0, 0.5));
    }
}
