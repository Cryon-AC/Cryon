package com.rajozost.anticheat.core.self;

/**
 * The firework rockets a modern client has that carry its own glide ({@code FireworkRocketEntity.attachedToEntity}): the
 * server makes them and takes them away, each some packets on their way. Network thread.
 */
public final class Rockets {

    /** Far more than a player can light in the three seconds one flies. */
    private static final int MAX = 32;
    private static final long NEVER = Long.MAX_VALUE;

    private final int[] id = new int[MAX];
    /** The transaction each came after, and the one it went after. */
    private final long[] came = new long[MAX];
    private final long[] went = new long[MAX];
    private int count;

    void came(int entityId, long seqBefore) {
        for (int i = 0; i < count; i++) {
            if (id[i] == entityId && went[i] == NEVER) {
                return;
            }
        }
        if (count == MAX) {
            remove(0);
        }
        id[count] = entityId;
        came[count] = seqBefore;
        went[count++] = NEVER;
    }

    void went(int entityId, long seqBefore) {
        for (int i = 0; i < count; i++) {
            if (id[i] == entityId && went[i] == NEVER) {
                went[i] = seqBefore;
            }
        }
    }

    /** The client gets a new world, without any. */
    void allWent(long seqBefore) {
        for (int i = 0; i < count; i++) {
            went[i] = Math.min(went[i], seqBefore);
        }
    }

    private void remove(int slot) {
        count--;
        for (int i = slot; i < count; i++) {
            id[i] = id[i + 1];
            came[i] = came[i + 1];
            went[i] = went[i + 1];
        }
    }

    /** At the end of a tick of a client that has answered {@code acked}: the most that may have carried it in it. */
    public int most(long acked) {
        int n = 0;
        for (int i = count - 1; i >= 0; i--) {
            if (went[i] < acked) {
                remove(i);
            } else if (came[i] <= acked) {
                n++;
            }
        }
        return n;
    }

    /** And how many of them surely did. */
    public int least(long acked) {
        int n = 0;
        for (int i = 0; i < count; i++) {
            n += came[i] < acked && went[i] > acked ? 1 : 0;
        }
        return n;
    }
}
