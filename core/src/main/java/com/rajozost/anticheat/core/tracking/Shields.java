package com.rajozost.anticheat.core.tracking;

/**
 * For how many ticks the client has shown other players with their shield up. A raise counts from the first tick that
 * begins after the client's answer to the transaction right behind the packet, as {@code LivingEntity} counts it.
 *
 * <p>Network thread. Bounded: a raise beyond {@value #MOST} at once is left out, and its player counts as unshielded.
 */
public final class Shields {

    static final int MOST = 16;
    private static final long UP = Long.MAX_VALUE;

    private final int[] ids = new int[MOST];
    /** Written after these transactions: the raise, and its end or {@link #UP}. */
    private final long[] raised = new long[MOST];
    private final long[] lowered = new long[MOST];
    private final int[] ticks = new int[MOST];
    private int count;

    /** Lifted, or not any more, in a packet written after transaction {@code seqBefore}. */
    public void set(int entityId, boolean up, long seqBefore) {
        for (int i = count - 1; i >= 0; i--) {
            if (ids[i] == entityId && lowered[i] == UP) {
                lowered[i] = up ? UP : seqBefore;
                return;
            }
        }
        if (up && count < MOST) {
            ids[count] = entityId;
            raised[count] = seqBefore;
            lowered[count] = UP;
            ticks[count++] = 0;
        }
    }

    /** The client ends a tick, having answered {@code ackedSeq}. */
    public void tick(long ackedSeq) {
        int kept = 0;
        for (int i = 0; i < count; i++) {
            if (lowered[i] < ackedSeq) {
                continue;
            }
            ids[kept] = ids[i];
            raised[kept] = raised[i];
            lowered[kept] = lowered[i];
            ticks[kept++] = ticks[i] + (raised[i] < ackedSeq ? 1 : 0);
        }
        count = kept;
    }

    /** A new world. */
    public void clear() {
        count = 0;
    }

    /** No client tick of late showed anybody's shield up. */
    public boolean none() {
        return count == 0;
    }

    /** The ticks the client has begun with this player's shield up, or 0. */
    public int ticks(int entityId) {
        int most = 0;
        for (int i = 0; i < count; i++) {
            most = ids[i] == entityId ? Math.max(most, ticks[i]) : most;
        }
        return most;
    }
}
