package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.movement.PredictionWorld;

/**
 * The blocks of a trace for PredictionA. A trace from 2026-11-17 on carries the server's blocks around the player
 * ({@code traceBlock}): a cell is known once it was written or lies well inside the area scanned around a position the
 * player sent (air is not written). Older traces carry none: the floor is inferred from where the client stood (a whole
 * or half block under a position it reported on the ground), every other cell near a position is taken as air and
 * cells at a non-block height under the feet are unknown. The inferred world misses walls, so it measures the model in
 * open play, not the check's verdicts.
 */
final class TraceWorld implements PredictionWorld {

    // A primitive map: a lookup allocates nothing, so PerfGuardTest measures PredictionA's allocation, not the world's.
    // One map and one lookup per read (the plugin's prediction world reads a per-tick array; three lookups here were
    // half of the load test's main-thread drain time, 2026-12-21). Per cell: a block's state (never negative), or
    // COVERED_AIR (air inside the scanned area), or FLAGGED (an inferred cell that is not known); a cell not in the map
    // is unknown. Blocks are never removed, and a cell is only flagged when it holds no block, so the order of writes
    // needs nothing more.
    private final LongIntMap cells = new LongIntMap();
    private static final int COVERED_AIR = -2;
    private static final int FLAGGED = -3;
    private boolean recorded;
    /** The boots' Depth Strider level if known (a test's server-side world), else -1 as in a trace. */
    int depthStrider = -1;

    void block(int x, int y, int z, int state) {
        if (state < 0) {
            throw new IllegalArgumentException("block state " + state);
        }
        recorded = true;
        cells.put(key(x, y, z), state);
    }

    boolean recorded() {
        return recorded;
    }

    /** A position the client sent: the server scanned around it (traces with blocks), or the floor under it. */
    void position(double x, double y, double z, boolean onGround) {
        int bx = floor(x);
        int by = floor(y);
        int bz = floor(z);
        if (recorded) {
            for (int i = -3; i <= 3; i++) {
                for (int j = -2; j <= 3; j++) {
                    for (int k = -3; k <= 3; k++) {
                        cover(key(bx + i, by + j, bz + k));
                    }
                }
            }
            return;
        }
        for (int i = -2; i <= 2; i++) {
            for (int j = -1; j <= 3; j++) {
                for (int k = -2; k <= 2; k++) {
                    cover(key(bx + i, by + j, bz + k));
                }
            }
        }
        if (!onGround) {
            return;
        }
        double frac = y - by;
        // Only a floor all four corners stand over is certain; a corner over another cell may hang over air.
        int c0x = floor(x - 0.3D);
        int c1x = floor(x + 0.3D);
        int c0z = floor(z - 0.3D);
        int c1z = floor(z + 0.3D);
        boolean one = c0x == c1x && c0z == c1z;
        for (int cx = c0x; cx <= c1x; cx++) {
            for (int cz = c0z; cz <= c1z; cz++) {
                long under = key(cx, by - 1, cz);
                long at = key(cx, by, cz);
                if (one && frac == 0.0D) {
                    cells.put(under, 1 << 4);
                } else if (one && frac == 0.5D) {
                    cells.put(at, 44 << 4);
                } else {
                    if (cells.get(at, FLAGGED) < 0) {
                        cells.put(at, FLAGGED);
                    }
                    if (cells.get(under, FLAGGED) < 0) {
                        cells.put(under, FLAGGED);
                    }
                }
            }
        }
    }

    @Override
    public int state(int x, int y, int z) {
        int s = cells.get(key(x, y, z), UNKNOWN);
        return s >= 0 ? s : s == COVERED_AIR ? 0 : UNKNOWN;
    }

    /** A cell inside the scanned area: air unless a block or a flag is already there. */
    private void cover(long k) {
        if (cells.get(k, UNKNOWN) == UNKNOWN) {
            cells.put(k, COVERED_AIR);
        }
    }

    @Override
    public void at(long ackedSequence) {
    }

    @Override
    public int depthStrider() {
        return depthStrider;
    }


    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return true;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    /** Open-addressing long to int map (linear probing; removal by backward shift). Test code. */
    static final class LongIntMap {
        private static final long EMPTY = Long.MIN_VALUE;
        private long[] keys = newKeys(1024);
        private int[] values = new int[1024];
        private int size;

        private static long[] newKeys(int n) {
            long[] k = new long[n];
            java.util.Arrays.fill(k, EMPTY);
            return k;
        }

        private int slot(long key) {
            long h = key * 0x9E3779B97F4A7C15L;
            return (int) (h ^ (h >>> 32)) & (keys.length - 1);
        }

        int get(long key, int missing) {
            int i = slot(key);
            while (keys[i] != EMPTY) {
                if (keys[i] == key) {
                    return values[i];
                }
                i = (i + 1) & (keys.length - 1);
            }
            return missing;
        }

        boolean containsKey(long key) {
            return get(key, Integer.MIN_VALUE) != Integer.MIN_VALUE;
        }

        void put(long key, int value) {
            if ((size + 1) * 2 > keys.length) {
                grow();
            }
            int i = slot(key);
            while (keys[i] != EMPTY) {
                if (keys[i] == key) {
                    values[i] = value;
                    return;
                }
                i = (i + 1) & (keys.length - 1);
            }
            keys[i] = key;
            values[i] = value;
            size++;
        }

        void remove(long key) {
            int i = slot(key);
            while (keys[i] != EMPTY) {
                if (keys[i] == key) {
                    keys[i] = EMPTY;
                    size--;
                    // Re-insert the rest of the cluster so lookups keep working.
                    int j = (i + 1) & (keys.length - 1);
                    while (keys[j] != EMPTY) {
                        long k = keys[j];
                        int v = values[j];
                        keys[j] = EMPTY;
                        size--;
                        put(k, v);
                        j = (j + 1) & (keys.length - 1);
                    }
                    return;
                }
                i = (i + 1) & (keys.length - 1);
            }
        }

        private void grow() {
            long[] oldKeys = keys;
            int[] oldValues = values;
            keys = newKeys(oldKeys.length * 2);
            values = new int[oldKeys.length * 2];
            size = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldKeys[i] != EMPTY) {
                    put(oldKeys[i], oldValues[i]);
                }
            }
        }
    }
}
