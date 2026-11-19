package com.rajozost.anticheat.core.check.wall;

/**
 * Remembers {@link BlockView#solid} answers for one attack: its target candidates, planes and parts look at mostly the
 * same blocks, and the platform's answer (world lookup, {@link BlockSync}, recent changes) is the expensive part.
 * Valid for one {@link #reset} only, since the answer depends on the attack's acknowledged sequence and on the time.
 * Not thread-safe; one per check instance, used on the main thread.
 */
public final class BlockCache implements BlockView {

    private static final int SIZE = 512;
    /** Above this many entries the table stops caching (probing stays short). */
    private static final int MAX_ENTRIES = SIZE * 3 / 4;

    private final long[] keys = new long[SIZE];
    private final int[] stamps = new int[SIZE];
    private final boolean[] values = new boolean[SIZE];
    private int stamp;
    private int entries;
    private BlockView view;
    private long lookups;

    /** Forgets every answer; later calls ask {@code view}. */
    public BlockCache reset(BlockView view) {
        this.view = view;
        entries = 0;
        if (++stamp == 0) {
            java.util.Arrays.fill(stamps, 0);
            stamp = 1;
        }
        return this;
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        long key = ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
        int slot = (int) (key ^ (key >>> 29) ^ (key >>> 41)) * 0x9E3779B9 >>> 23;
        for (int i = 0; i < SIZE; i++) {
            int s = (slot + i) & (SIZE - 1);
            if (stamps[s] != stamp) {
                boolean solid = ask(x, y, z, ackedSequence);
                if (entries < MAX_ENTRIES) {
                    keys[s] = key;
                    values[s] = solid;
                    stamps[s] = stamp;
                    entries++;
                }
                return solid;
            }
            if (keys[s] == key) {
                return values[s];
            }
        }
        return ask(x, y, z, ackedSequence);
    }

    private boolean ask(int x, int y, int z, long ackedSequence) {
        lookups++;
        return view.solid(x, y, z, ackedSequence);
    }

    /** Calls passed on to the platform's view since this cache was made. */
    public long lookups() {
        return lookups;
    }
}
