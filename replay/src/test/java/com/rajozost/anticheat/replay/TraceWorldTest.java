package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.movement.BlockStates;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link TraceWorld} keeps one cell map for speed; this pins its answers to the plain three-set model it replaced
 * (written blocks win, then an unknown flag, then the scanned area as air, else unknown), so a later speed-up cannot
 * change what PredictionA sees in the corpus.
 */
class TraceWorldTest {

    private static final int UNKNOWN = BlockStates.UNKNOWN;

    @Test
    void writtenBlockWinsOverEverything() {
        TraceWorld world = new TraceWorld();
        world.block(0, 64, 0, 0);
        world.position(0.5D, 64.0D, 0.5D, false);
        assertEquals(0, world.state(0, 64, 0), "explicit air stays air after a scan");
        world.block(0, 64, 0, 7 << 4);
        assertEquals(7 << 4, world.state(0, 64, 0), "a later block replaces the earlier one");
        assertEquals(0, world.state(1, 64, 1), "scanned cell is air");
        assertEquals(UNKNOWN, world.state(10, 64, 10), "unscanned cell is unknown");
    }

    @Test
    void inferredFloorBeatsAnEarlierFlagButAFlagNeverHidesABlock() {
        TraceWorld world = new TraceWorld();
        // A corner over two cells: both the cell at the feet and the one under them are uncertain.
        world.position(0.1D, 64.0D, 0.5D, true);
        assertEquals(UNKNOWN, world.state(0, 63, 0));
        assertEquals(UNKNOWN, world.state(-1, 63, 0));
        // Standing squarely on the same cell later proves the floor.
        world.position(0.5D, 64.0D, 0.5D, true);
        assertEquals(1 << 4, world.state(0, 63, 0));
        // An uncertain stance afterwards does not hide the known floor.
        world.position(0.1D, 64.0D, 0.5D, true);
        assertEquals(1 << 4, world.state(0, 63, 0));
        assertEquals(UNKNOWN, world.state(-1, 63, 0));
        // A scan after a flag keeps the flag.
        world.position(-0.5D, 65.5D, 0.5D, false);
        assertEquals(UNKNOWN, world.state(-1, 63, 0));
    }

    @Test
    void negativeStatesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new TraceWorld().block(0, 0, 0, -1));
    }

    @Test
    void matchesTheThreeSetModelOnRandomTraces() {
        for (int seed = 0; seed < 40; seed++) {
            Random random = new Random(seed);
            TraceWorld world = new TraceWorld();
            Reference ref = new Reference();
            for (int event = 0; event < 300; event++) {
                int r = random.nextInt(10);
                if (r == 0 && event > 150) {
                    int x = random.nextInt(9) - 4;
                    int y = 60 + random.nextInt(8);
                    int z = random.nextInt(9) - 4;
                    int state = random.nextInt(4) == 0 ? 0 : random.nextInt(200) << 4;
                    world.block(x, y, z, state);
                    ref.block(x, y, z, state);
                } else {
                    double x = random.nextInt(9) - 4 + pick(random);
                    double y = 62 + random.nextInt(4) + (random.nextInt(3) == 0 ? 0.5D : random.nextBoolean()
                            ? 0.0D : random.nextDouble());
                    double z = random.nextInt(9) - 4 + pick(random);
                    boolean onGround = random.nextInt(3) != 0;
                    world.position(x, y, z, onGround);
                    ref.position(x, y, z, onGround);
                }
                if (event % 25 == 24) {
                    for (int x = -8; x <= 8; x++) {
                        for (int y = 56; y <= 72; y++) {
                            for (int z = -8; z <= 8; z++) {
                                assertEquals(ref.state(x, y, z), world.state(x, y, z),
                                        "seed " + seed + " event " + event + " cell " + x + "," + y + "," + z);
                            }
                        }
                    }
                }
            }
        }
    }

    /** A fraction that puts the 0.6-wide box inside one cell, across two, or at the edges. */
    private static double pick(Random random) {
        switch (random.nextInt(4)) {
            case 0:
                return 0.5D;
            case 1:
                return 0.3D;
            case 2:
                return 0.7D;
            default:
                return random.nextDouble();
        }
    }

    /** The model before the single map (2026-12-21): three plain sets, slow but obvious. */
    private static final class Reference {
        private final Map<Long, Integer> blocks = new HashMap<>();
        private final Set<Long> covered = new HashSet<>();
        private final Set<Long> unknown = new HashSet<>();
        private boolean recorded;

        void block(int x, int y, int z, int state) {
            recorded = true;
            blocks.put(key(x, y, z), state);
        }

        void position(double x, double y, double z, boolean onGround) {
            int bx = (int) Math.floor(x);
            int by = (int) Math.floor(y);
            int bz = (int) Math.floor(z);
            int h = recorded ? 3 : 2;
            int low = recorded ? -2 : -1;
            for (int i = -h; i <= h; i++) {
                for (int j = low; j <= 3; j++) {
                    for (int k = -h; k <= h; k++) {
                        covered.add(key(bx + i, by + j, bz + k));
                    }
                }
            }
            if (recorded || !onGround) {
                return;
            }
            double frac = y - by;
            int c0x = (int) Math.floor(x - 0.3D);
            int c1x = (int) Math.floor(x + 0.3D);
            int c0z = (int) Math.floor(z - 0.3D);
            int c1z = (int) Math.floor(z + 0.3D);
            boolean one = c0x == c1x && c0z == c1z;
            for (int cx = c0x; cx <= c1x; cx++) {
                for (int cz = c0z; cz <= c1z; cz++) {
                    long under = key(cx, by - 1, cz);
                    long at = key(cx, by, cz);
                    if (one && frac == 0.0D) {
                        blocks.put(under, 1 << 4);
                        unknown.remove(under);
                    } else if (one && frac == 0.5D) {
                        blocks.put(at, 44 << 4);
                        unknown.remove(at);
                    } else {
                        if (!blocks.containsKey(at)) {
                            unknown.add(at);
                        }
                        if (!blocks.containsKey(under)) {
                            unknown.add(under);
                        }
                    }
                }
            }
        }

        int state(int x, int y, int z) {
            long k = key(x, y, z);
            Integer s = blocks.get(k);
            if (s != null) {
                return s;
            }
            return unknown.contains(k) || !covered.contains(k) ? UNKNOWN : 0;
        }

        private static long key(int x, int y, int z) {
            return ((long) x << 40) ^ ((long) y << 20) ^ (z & 0xFFFFFL);
        }
    }
}
