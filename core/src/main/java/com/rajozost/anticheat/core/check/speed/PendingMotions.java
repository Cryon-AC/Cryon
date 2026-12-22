package com.rajozost.anticheat.core.check.speed;

/**
 * The velocities ({@code S12}) and explosions ({@code S27}) the server sent that the client may not have applied yet,
 * each by the transaction written before it. None is lost: beyond {@link #CAPACITY} unanswered ones, every tick may
 * carry one until the newest that did not fit is answered. Network thread; no allocation.
 */
public final class PendingMotions {

    static final int CAPACITY = 8;

    /** Unanswered sequences, oldest first; a ring. */
    private final long[] seqs = new long[CAPACITY];
    private int head;
    private int count;
    /** Newest sequence that did not fit; -1: none. */
    private long overflowSeq = -1;

    /** One was written; {@code seq} is the transaction written before it. */
    public void sent(long seq) {
        if (count == CAPACITY) {
            overflowSeq = seq;
            return;
        }
        seqs[(head + count) % CAPACITY] = seq;
        count++;
    }

    /** One client tick that had answered {@code acked}: true if it may have applied one of them. */
    public boolean tick(long acked) {
        boolean motion = false;
        while (count > 0 && seqs[head] <= acked) {
            motion = true;
            if (seqs[head] == acked) {
                break;
            }
            head = (head + 1) % CAPACITY;
            count--;
        }
        if (overflowSeq >= 0) {
            motion = true;
            if (overflowSeq < acked) {
                overflowSeq = -1;
            }
        }
        return motion;
    }
}
