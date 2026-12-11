package com.rajozost.anticheat.core;

/**
 * Server-set rotations ({@code S08} of any kind, {@code S07}) the client may not have applied yet, as the transaction
 * sequence written before each, and whether one may have been applied in the tick that just ended.
 */
final class ServerRotations {

    private static final int CAPACITY = 16;
    private final long[] seqs = new long[CAPACITY];
    private int count;
    private boolean overflow;
    private long ackedAtLastTick;
    private boolean forcedThisTick;

    void record(long sentSequence) {
        if (count == CAPACITY) {
            // The client is far behind; treat every tick as forced until it has caught up.
            overflow = true;
            System.arraycopy(seqs, 1, seqs, 0, count - 1);
            count--;
        }
        seqs[count++] = sentSequence;
    }

    /**
     * A rotation written after transaction s is certainly applied once a later transaction is acknowledged and
     * certainly not applied while s is not, so it may have been applied between two tick-ending flying packets exactly
     * when s lies between the acknowledged sequences at those two packets (inclusive).
     */
    void endTick(long acked) {
        boolean forced = overflow;
        int keep = 0;
        for (int i = 0; i < count; i++) {
            long s = seqs[i];
            if (s >= ackedAtLastTick && s <= acked) {
                forced = true;
            }
            if (s >= acked) {
                seqs[keep++] = s;
            }
        }
        count = keep;
        if (count == 0) {
            overflow = false;
        }
        ackedAtLastTick = acked;
        forcedThisTick = forced;
    }

    /** The acknowledged sequence at the previous tick-ending flying packet. */
    long ackedAtLastTick() {
        return ackedAtLastTick;
    }

    boolean forcedThisTick() {
        return forcedThisTick;
    }
}
