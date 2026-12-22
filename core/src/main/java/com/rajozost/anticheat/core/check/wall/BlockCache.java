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
    /** {@link BlockView#rayShape} answers, valid where {@link #shapeAsked} is set. */
    private final int[] shapeValues = new int[SIZE];
    private final boolean[] shapeAsked = new boolean[SIZE];
    private int stamp;
    private int entries;
    private BlockView view;
    private long lookups;
    private boolean shapes;

    /** Forgets every answer; later calls ask {@code view}. Counts full cubes only until {@link #shapes(boolean)}. */
    public BlockCache reset(BlockView view) {
        this.view = view;
        shapes = false;
        entries = 0;
        if (++stamp == 0) {
            java.util.Arrays.fill(stamps, 0);
            stamp = 1;
        }
        return this;
    }

    /**
     * Lets proofs count the blocks' ray shapes too (WallD) or not; the answers kept so far stay valid either way.
     * Ray shapes are asked only for blocks that are not solid, and only while this is on.
     */
    public BlockCache shapes(boolean on) {
        shapes = on && view.shapes();
        return this;
    }

    @Override
    public boolean shapes() {
        return shapes;
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        int s = slot(x, y, z, ackedSequence);
        return s >= 0 ? values[s] : ask(x, y, z, ackedSequence);
    }

    @Override
    public int rayShape(int x, int y, int z, long ackedSequence) {
        if (!shapes) {
            return RayShapes.NONE;
        }
        int s = slot(x, y, z, ackedSequence);
        if (s < 0) {
            lookups++;
            return view.rayShape(x, y, z, ackedSequence);
        }
        if (!shapeAsked[s]) {
            lookups++;
            shapeValues[s] = values[s] ? RayShapes.NONE : view.rayShape(x, y, z, ackedSequence);
            shapeAsked[s] = true;
        }
        return shapeValues[s];
    }

    /** Not remembered, like {@link #type}. */
    @Override
    public int pose(double x, double y, double z, double scale, boolean swims, long ackedSequence, long lastAcked,
                    long lastNanos) {
        return view.pose(x, y, z, scale, swims, ackedSequence, lastAcked, lastNanos);
    }

    /** Not remembered: asked only for an attack that would fail. */
    @Override
    public int type(int x, int y, int z, long ackedSequence) {
        lookups++;
        return view.type(x, y, z, ackedSequence);
    }

    /** The slot holding this block's answers (asking {@link #solid} for a new one), or -1 if the table is full. */
    private int slot(int x, int y, int z, long ackedSequence) {
        long key = ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
        int slot = (int) (key ^ (key >>> 29) ^ (key >>> 41)) * 0x9E3779B9 >>> 23;
        for (int i = 0; i < SIZE; i++) {
            int s = (slot + i) & (SIZE - 1);
            if (stamps[s] != stamp) {
                if (entries >= MAX_ENTRIES) {
                    return -1;
                }
                keys[s] = key;
                values[s] = ask(x, y, z, ackedSequence);
                shapeAsked[s] = false;
                stamps[s] = stamp;
                entries++;
                return s;
            }
            if (keys[s] == key) {
                return s;
            }
        }
        return -1;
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
