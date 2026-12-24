package com.rajozost.anticheat.core.check.wall;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** {@link BlockSync#untouched}: one answer for a box, the same as {@link BlockSync#clientState} for each block. */
class UntouchedBlocksTest {

    private static final long MS = 1_000_000L;
    private static final int STONE = 1 << 4;
    private static final int SIZE = 9;

    @Test
    void everyBlockOfAnUntouchedBoxIsTheWorlds() {
        int untouched = 0;
        int touched = 0;
        for (int seed = 0; seed < 300; seed++) {
            Random random = new Random(seed);
            BlockSync sync = new BlockSync();
            long now = 10_000L * MS;
            long seq = 1;
            for (int cx = -1; cx <= 1; cx++) {
                for (int cz = -1; cz <= 1; cz++) {
                    if (random.nextInt(12) != 0) {
                        sync.chunkLoaded(cx, cz, seq, now);
                    }
                }
            }
            for (int step = 0; step < 60; step++) {
                now += random.nextInt(8) == 0 ? 6_000L * MS : 50L * MS;
                seq++;
                long acked = seq - random.nextInt(4);
                change(sync, random, seq, now, acked);
                sync.reconcile((x, y, z) -> (x + y + z & 7) == 0 ? 0 : STONE);
                int x0 = random.nextInt(40) - 20;
                int y0 = 58 + random.nextInt(8);
                int z0 = random.nextInt(40) - 20;
                if (!sync.untouched(x0, y0, z0, x0 + SIZE - 1, y0 + SIZE - 1, z0 + SIZE - 1, acked, now)) {
                    touched++;
                    continue;
                }
                untouched++;
                for (int x = x0; x < x0 + SIZE; x++) {
                    for (int y = y0; y < y0 + SIZE; y++) {
                        for (int z = z0; z < z0 + SIZE; z++) {
                            assertEquals(STONE, sync.clientState(x, y, z, STONE, null, acked, now, now));
                            assertFalse(sync.lastTimed());
                            assertEquals(BlockSync.COLUMN_LOADED, sync.column(x, z, acked));
                        }
                    }
                }
            }
        }
        assertTrue(untouched > 1_000 && touched > 1_000, untouched + " untouched, " + touched + " touched");
    }

    private static void change(BlockSync sync, Random random, long seq, long now, long acked) {
        int x = random.nextInt(40) - 20;
        int y = 60 + random.nextInt(8);
        int z = random.nextInt(40) - 20;
        switch (random.nextInt(9)) {
            case 0:
                sync.blockDug(x, y, z, random.nextBoolean(), random.nextBoolean(), STONE, seq, now, acked);
                break;
            case 1:
                sync.blockPlaced(x, y, z, STONE, BlockSync.ACTIVATE_HERE, seq, now, acked);
                break;
            case 2:
                sync.blockClicked(x, y, z, BlockSync.ACTIVATE_HERE, seq, now, acked);
                break;
            case 3:
                sync.blockSent(x, y, z, random.nextBoolean() ? STONE : 0, seq, now, acked);
                break;
            case 4:
                sync.chunkUnloaded(x >> 4, z >> 4, seq, acked);
                break;
            case 5:
                sync.chunkLoaded(x >> 4, z >> 4, seq, now);
                break;
            case 6:
                sync.chunkUpdated(x >> 4, z >> 4, GhostBlocks.ALL_SECTIONS, seq, now);
                break;
            default:
                break;
        }
    }
}
