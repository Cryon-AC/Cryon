package com.rajozost.anticheat.core.check.noslow;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * The server packets on their way to a 1.7/1.8 client that end its item use ({@code S2F} for the stack in hand, {@code
 * S30}, {@code S09}), oldest first. One ends the use when the client processes it, after it answered the transaction
 * written before that packet: until that answer the use surely goes on, also one the client started meanwhile.
 */
public final class ServerEnds {

    /** Ends under way that are told apart; a use sent behind more of them is not sure. */
    private static final int MAX_ENDS = 16;
    /** {@link #first}: the first end on its way is not known. */
    public static final long UNKNOWN = -1L;

    /** The transactions written before the ends the client has not certainly processed. */
    private final long[] seqs = new long[MAX_ENDS];
    private int count;
    /** The transaction before the last end, and whether the ring had no room for one that is under way. */
    private long last = Long.MIN_VALUE;
    private boolean lost;

    /** An end is being written. */
    public void add(PlayerContext player) {
        last = player.latency().sentSequence();
        settle(player.latency().ackedSequence());
        if (count == MAX_ENDS) {
            lost = true;
        } else if (count == 0 || seqs[count - 1] != last) {
            seqs[count++] = last;
        }
    }

    /**
     * For a use the client starts now: the transaction before the first end on its way, {@link Long#MAX_VALUE} with
     * none, or {@link #UNKNOWN}. Also of one written before the client switched to this slot, which no end of the use in
     * hand then told.
     */
    public long first(PlayerContext player) {
        if (player.hand().handProven()) {
            count = 0;
            lost = false;
        }
        settle(player.latency().ackedSequence());
        return lost ? UNKNOWN : Math.min(count == 0 ? Long.MAX_VALUE : seqs[0], player.hand().handChangeSeq());
    }

    /** Drops the ends the client has processed: it answered a transaction written after them. */
    private void settle(long acked) {
        int done = 0;
        while (done < count && acked > seqs[done]) {
            done++;
        }
        if (done > 0) {
            System.arraycopy(seqs, done, seqs, 0, count - done);
            count -= done;
        }
        lost &= acked <= last;
    }
}
