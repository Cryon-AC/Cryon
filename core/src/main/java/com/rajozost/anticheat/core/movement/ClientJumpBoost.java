package com.rajozost.anticheat.core.movement;

/**
 * The Jump Boost level (amplifier + 1, 0 without) a 1.8.9 client holds, tick by tick. The {@code S1D} amplifier is a
 * signed byte, so 128-255 jump lower ({@code EntityLivingBase.jump} adds {@code (amplifier + 1) * 0.1}); {@code S1E} and
 * a new entity clear it.
 *
 * <p>Each change is tied to the transaction written before it: the client has processed it once it answered a later one,
 * may have when it answered that one, and has not before. Several may be on their way at once (a kit that clears the
 * effects and gives its own), each with a tick of its own between them.
 *
 * <p>Network thread. No allocation per tick.
 */
public final class ClientJumpBoost {

    private static final int CAPACITY = 8;

    private int level;
    private final int[] pending = new int[CAPACITY];
    private final long[] seqs = new long[CAPACITY];
    private int size;
    /** A change was forgotten (more on their way than are kept): not known until the client answered past this one. */
    private long lostSeq = -1L;
    private int alt;
    private int levels = 1;

    /** A change to {@code level} written after transaction {@code seq}. */
    public void server(long acked, int level, long seq) {
        settle(acked);
        if (size == CAPACITY) {
            lostSeq = seqs[size - 1];
            remove(1);
        }
        pending[size] = level;
        seqs[size] = seq;
        size++;
    }

    /** The client's tick, with {@code acked} the last transaction it answered. */
    public void tick(long acked) {
        settle(acked);
        alt = level;
        levels = lostSeq >= 0L ? 3 : 1;
        for (int k = 0; k < size && seqs[k] <= acked; k++) {
            if (pending[k] == level || levels > 1 && pending[k] == alt) {
                continue;
            }
            alt = pending[k];
            levels++;
        }
    }

    private void settle(long acked) {
        int done = 0;
        while (done < size && seqs[done] < acked) {
            level = pending[done++];
        }
        if (done > 0) {
            remove(done);
        }
        if (acked > lostSeq) {
            lostSeq = -1L;
        }
    }

    private void remove(int n) {
        size -= n;
        System.arraycopy(pending, n, pending, 0, size);
        System.arraycopy(seqs, n, seqs, 0, size);
    }

    /** The level the client held before any change it may be processing. */
    public int level() {
        return level;
    }

    /** The other level it may hold ({@link #levels} 2), else {@link #level}. */
    public int alt() {
        return alt;
    }

    /** How many different levels it may hold in this tick: 1 known, more than 2 are not told apart. */
    public int levels() {
        return levels;
    }
}
