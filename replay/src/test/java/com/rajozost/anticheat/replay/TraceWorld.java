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

    // Primitive maps: a lookup allocates nothing, so PerfGuardTest measures PredictionA's allocation, not the world's.
    private final LongIntMap blocks = new LongIntMap();
    private final LongIntMap covered = new LongIntMap();
    private final LongIntMap unknown = new LongIntMap();
    private boolean recorded;
    /** The boots' Depth Strider level if known (a test's server-side world), else -1 as in a trace. */
    int depthStrider = -1;
    /** Own placements ({@link #placement}): cell to index in the arrays below. */
    private final LongIntMap placed = new LongIntMap();
    private int[] placedPrior = new int[64];
    private long[] placedNanos = new long[64];
    private long[] placedSettle = new long[64];
    private int placedCount;
    private long tickAcked = Long.MAX_VALUE;
    private long tickNanos = Long.MAX_VALUE;

    void block(int x, int y, int z, int state) {
        recorded = true;
        blocks.put(key(x, y, z), state);
    }

    /**
     * A simulation's own placement over air, as the plugin's {@code BlockSync} knows it: the server set {@code state}
     * at {@code nanos} (the click's arrival) and the first transaction written after its echo is {@code settleSequence}.
     * A tick whose flying packet arrived before the click sees air, a later one the block {@link #OR_AIR} until the
     * client answered that transaction, then the block. Another change of the cell is a plain {@link #block}.
     */
    void placement(int x, int y, int z, int state, long nanos, long settleSequence) {
        long k = key(x, y, z);
        int prior = blocks.get(k, Integer.MIN_VALUE);
        if (prior == state) {
            return;
        }
        block(x, y, z, state);
        if (prior != 0 || state == 0) {
            placed.remove(k);
            return;
        }
        int i = placed.get(k, -1);
        if (i < 0) {
            if (placedCount == placedPrior.length) {
                placedPrior = java.util.Arrays.copyOf(placedPrior, placedCount * 2);
                placedNanos = java.util.Arrays.copyOf(placedNanos, placedCount * 2);
                placedSettle = java.util.Arrays.copyOf(placedSettle, placedCount * 2);
            }
            i = placedCount++;
            placed.put(k, i);
        }
        placedPrior[i] = prior;
        placedNanos[i] = nanos;
        placedSettle[i] = settleSequence;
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
                        covered.put(key(bx + i, by + j, bz + k), 1);
                    }
                }
            }
            return;
        }
        for (int i = -2; i <= 2; i++) {
            for (int j = -1; j <= 3; j++) {
                for (int k = -2; k <= 2; k++) {
                    covered.put(key(bx + i, by + j, bz + k), 1);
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
                    blocks.put(under, 1 << 4);
                    unknown.remove(under);
                } else if (one && frac == 0.5D) {
                    blocks.put(at, 44 << 4);
                    unknown.remove(at);
                } else {
                    if (!blocks.containsKey(at)) {
                        unknown.put(at, 1);
                    }
                    if (!blocks.containsKey(under)) {
                        unknown.put(under, 1);
                    }
                }
            }
        }
    }

    @Override
    public int state(int x, int y, int z) {
        long k = key(x, y, z);
        int s = blocks.get(k, Integer.MIN_VALUE);
        if (s != Integer.MIN_VALUE) {
            if (placedCount > 0) {
                int i = placed.get(k, -1);
                if (i >= 0 && tickNanos < placedNanos[i]) {
                    return placedPrior[i];
                }
                if (i >= 0 && tickAcked < placedSettle[i]) {
                    return s | OR_AIR;
                }
            }
            return s;
        }
        if (unknown.containsKey(k) || !covered.containsKey(k)) {
            return UNKNOWN;
        }
        return 0;
    }

    @Override
    public void at(long ackedSequence) {
        tickAcked = Long.MAX_VALUE;
        tickNanos = Long.MAX_VALUE;
    }

    @Override
    public void at(long ackedSequence, long tickNanos) {
        tickAcked = ackedSequence;
        this.tickNanos = tickNanos;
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
