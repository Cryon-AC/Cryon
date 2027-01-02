package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * Since when a client knows something that no player can foresee: it answered a transaction written right after it. A
 * module may read a packet and act before its client answers anything, so until then it can have known from one fastest
 * round trip after the packet was written, less a tick: a client that answers at the same point of each of its ticks has
 * up to a tick of waiting in all of its round trips. Network thread only, no allocation.
 */
final class Told {

    private static final long TICK = 50_000_000L;

    private long transaction = Long.MAX_VALUE;
    private long written;
    /** When it answered; 0: not yet. */
    private long answered;

    /** It is told at {@code nanos}; the answer to {@code transaction} or a later one says that it was. */
    void write(long transaction, long nanos) {
        this.transaction = transaction;
        written = nanos;
        answered = 0L;
    }

    void answer(long sequence, long nanos) {
        if (answered == 0L && sequence >= transaction) {
            answered = nanos;
        }
    }

    boolean answered() {
        return answered != 0L;
    }

    /** For how long it may have known by {@code nanos}; negative: it cannot know yet. */
    long since(PlayerContext player, long nanos) {
        if (answered != 0L) {
            return nanos - answered;
        }
        long floor = player.latency().floorNanos(nanos);
        long past = nanos - written - floor;
        return floor < 0L || past < -TICK ? -1L : Math.max(0L, past);
    }
}
