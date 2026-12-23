package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.BlockStates;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TraceWorld} keeps one cell map for speed; this pins its answers to the plain three-set model it replaced
 * (written blocks win, then an unknown flag, then the scanned area as air, else unknown), so a later speed-up cannot
 * change what PredictionA sees in the corpus.
 */
class TraceWorldTest {

    private static final int UNKNOWN = BlockStates.UNKNOWN;

    /** A block dug out and put back at once: a tick from before the dig stood beside it, one between beside air. */
    @Test
    void aBlockThatComesBackAfterADigIsNotKnownBefore() {
        TraceWorld world = new TraceWorld();
        long ms = 1_000_000L;
        world.block(0, 64, 0, 48);
        world.dig(0, 64, 0, 1000 * ms, 5);
        world.at(4, 900 * ms);
        assertEquals(48, world.state(0, 64, 0));
        world.placement(0, 64, 0, 48, 1050 * ms, 6);
        assertEquals(BlockStates.UNKNOWN, world.state(0, 64, 0));
        world.at(6, 1100 * ms);
        assertEquals(48, world.state(0, 64, 0));
        // Long after: air until the click.
        world.dig(0, 64, 0, 2000 * ms, 7);
        world.placement(0, 64, 0, 48, 9000 * ms, 9);
        world.at(8, 8900 * ms);
        assertEquals(0, world.state(0, 64, 0));
    }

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

    /** #174: the columns as {@code BlockSync.column} tells the plugin, from the trace's chunk records. */
    @Test
    void chunkRecordsFollowTheColumnsTheClientHas() {
        TraceWorld world = new TraceWorld();
        int stone = 1 << 4;
        world.block(5, 64, 5, stone);
        world.at(0L);
        assertTrue(world.columnLoaded(100, 100), "a trace without chunk records: every column is loaded");
        assertEquals(stone, world.state(5, 64, 5));

        world.chunk(ConnectionEvents.CHUNK_NEW_WORLD, 0, 0, 3L);
        world.chunk(ConnectionEvents.CHUNK_LOAD, 0, 0, 4L);
        world.at(3L);
        assertTrue(world.columnLoaded(5, 5), "new world not answered yet: the old one may still stand");
        assertEquals(UNKNOWN, world.state(5, 64, 5));
        assertEquals(UNKNOWN, world.state(20, 64, 5));
        world.at(4L);
        assertTrue(world.columnLoaded(5, 5), "chunk sent, not answered: maybe loaded");
        assertEquals(UNKNOWN, world.state(5, 64, 5), "in flight: its blocks are not known");
        assertFalse(world.columnLoaded(20, 5), "never sent in the new world: empty");
        assertEquals(0, world.state(20, 64, 5));
        assertFalse(world.columnLoaded(-1, 5), "the column west of 0 is another one");
        world.at(5L);
        assertTrue(world.columnLoaded(5, 5));
        assertEquals(stone, world.state(5, 64, 5), "answered: the trace's blocks");

        world.chunk(ConnectionEvents.CHUNK_UPDATE, 0, 0, 6L);
        world.at(6L);
        assertEquals(UNKNOWN, world.state(5, 64, 5), "new sections in flight");
        world.chunk(ConnectionEvents.CHUNK_UPDATE, 1, 0, 6L);
        assertFalse(world.columnLoaded(20, 5), "sections for a column it lacks change nothing");
        world.at(7L);
        assertEquals(stone, world.state(5, 64, 5));

        world.chunk(ConnectionEvents.CHUNK_UNLOAD, 0, 0, 8L);
        world.at(8L);
        assertTrue(world.columnLoaded(5, 5), "unload in flight: maybe still there");
        assertEquals(UNKNOWN, world.state(5, 64, 5));
        world.at(9L);
        assertFalse(world.columnLoaded(5, 5), "unload answered: empty");
        assertEquals(0, world.state(5, 64, 5));
    }

    @Test
    void aTraceStartedMidSessionKeepsTheColumnsItNeverNamesLoaded() {
        TraceWorld world = new TraceWorld();
        int stone = 1 << 4;
        world.block(5, 64, 5, stone);
        world.block(37, 64, 5, stone);
        world.chunk(ConnectionEvents.CHUNK_LOAD, 2, 0, 2L);
        world.chunk(ConnectionEvents.CHUNK_UPDATE, 0, 0, 2L);
        world.at(2L);
        assertEquals(UNKNOWN, world.state(37, 64, 5), "sent in the trace, not answered");
        assertEquals(UNKNOWN, world.state(5, 64, 5), "loaded before the trace, sections in flight");
        assertTrue(world.columnLoaded(100, 5), "never named: loaded before the trace started");
        world.at(3L);
        assertEquals(stone, world.state(37, 64, 5));
        assertEquals(stone, world.state(5, 64, 5));
        world.chunk(ConnectionEvents.CHUNK_UNLOAD, 0, 0, 3L);
        world.at(4L);
        assertTrue(world.columnLoaded(5, 5), "dropped, but the plugin may not follow unloads: not known");
        assertEquals(UNKNOWN, world.state(5, 64, 5));
        assertEquals(stone, world.state(37, 64, 5));
    }

    /** A trace's start: the columns as the plugin followed them, those the client had answered known at once. */
    @Test
    void theColumnsAtATracesStartAreKnownAtOnceWhereAnswered() {
        TraceWorld world = new TraceWorld();
        int stone = 1 << 4;
        world.block(5, 64, 5, stone);
        world.block(21, 64, 5, stone);
        int answered = ConnectionEvents.CHUNK_ANSWERED;
        world.chunk(ConnectionEvents.CHUNK_NEW_WORLD | answered, 0, 0, 0L);
        world.chunk(ConnectionEvents.CHUNK_LOAD | answered, 0, 0, 0L);
        world.chunk(ConnectionEvents.CHUNK_LOAD, 1, 0, 0L);
        world.at(0L);
        assertEquals(stone, world.state(5, 64, 5), "answered before the trace");
        assertEquals(UNKNOWN, world.state(21, 64, 5), "in flight at the start");
        assertFalse(world.columnLoaded(100, 5), "never sent in a followed world: empty");
        world.at(1L);
        assertEquals(stone, world.state(21, 64, 5));
    }

    /** The join is not followed (the checks attach after it): a column not sent since is never known. */
    @Test
    void anUnfollowedNewWorldKeepsColumnsNotSentSinceUnknown() {
        TraceWorld world = new TraceWorld();
        int stone = 1 << 4;
        world.block(5, 64, 5, stone);
        world.chunk(ConnectionEvents.CHUNK_NEW_WORLD_UNFOLLOWED, 0, 0, 0L);
        world.chunk(ConnectionEvents.CHUNK_LOAD, 0, 0, 1L);
        world.at(100L);
        assertEquals(stone, world.state(5, 64, 5), "sent after it and answered");
        assertTrue(world.columnLoaded(3100, 0), "never sent: maybe loaded, maybe empty");
        assertEquals(UNKNOWN, world.state(3100, 4, 0));
        world.chunk(ConnectionEvents.CHUNK_UNLOAD, 0, 0, 101L);
        world.at(200L);
        assertTrue(world.columnLoaded(5, 5), "the plugin does not follow unloads then");
        assertEquals(UNKNOWN, world.state(5, 64, 5));
        world.chunk(ConnectionEvents.CHUNK_NEW_WORLD, 0, 0, 200L);
        world.at(201L);
        assertFalse(world.columnLoaded(3100, 0), "a followed new world, answered: empty");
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
