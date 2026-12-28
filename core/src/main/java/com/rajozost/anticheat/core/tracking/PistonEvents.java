package com.rajozost.anticheat.core.tracking;

/** The last pistons a client was told of: it moves their blocks itself, in ticks of its own. */
final class PistonEvents {

    private static final int SIZE = 16;
    /** Twelve pushed blocks and the head. */
    private static final int REACH = 13;
    /** How long a client may be moving a piston's blocks after the server wrote its event: the ping and three ticks. */
    private static final long NANOS = 2_000_000_000L;

    private final int[] at = new int[SIZE * 3];
    private final long[] nanos = new long[SIZE];
    private int count;

    void clear() {
        count = 0;
    }

    /** In place of the oldest if there is no room. */
    void add(int x, int y, int z, long now) {
        int i = 0;
        if (count < SIZE) {
            i = count++;
        } else {
            for (int k = 1; k < SIZE; k++) {
                if (nanos[k] < nanos[i]) {
                    i = k;
                }
            }
        }
        at[i * 3] = x;
        at[i * 3 + 1] = y;
        at[i * 3 + 2] = z;
        nanos[i] = now;
    }

    /** Whether one may be moving the block at {@code tick}. */
    boolean near(int x, int y, int z, long tick) {
        for (int i = 0; i < count; i++) {
            if (tick - nanos[i] < NANOS && Math.abs(x - at[i * 3]) <= REACH && Math.abs(y - at[i * 3 + 1]) <= REACH
                    && Math.abs(z - at[i * 3 + 2]) <= REACH) {
                return true;
            }
        }
        return false;
    }
}
