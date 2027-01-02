package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.latency.SocketAcks;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * Whether one connection itself shows that the player's own machine is at its other end, for an address that a few accounts
 * share ({@link PeerGuard.Verdict#HOUSEHOLD}): the game once answered as soon as the kernel's own round trip allows. Behind
 * a machine that ends TCP the game is further away than the one that acknowledges. Holding packets back only makes the
 * game slower, so it never shows more than there is.
 *
 * <p>Like {@link SocketAcks#direct}, which needs the samples that the checks only get once this says yes, and goes on
 * asking it then. On the connection's network thread; {@link #shown} on any.
 */
final class OwnMachine {

    /** The kernel's bound is up to 10 ms too long, so a nearer machine may be a proxy next door with the player behind it. */
    static final long NEAREST_NANOS = 15_000_000L;
    /** The bound falls while the first samples come. */
    static final long NEW_NANOS = 10_000_000_000L;
    /** A sample may see an acknowledgement at once. */
    private static final long AT_ONCE_NANOS = 2_000_000L;

    private long firstRead = Stamps.NEVER;
    private long least = Long.MAX_VALUE;
    private volatile boolean shown;

    /**
     * @param writtenNanos when the last thing that the other end acknowledged was written, or {@link Stamps#NEVER}
     * @param rttMicros    the kernel's upper bound of its round trip, or -1
     * @param fastestNanos the game's fastest answer, or MAX_VALUE
     */
    void onSample(long readNanos, long writtenNanos, int rttMicros, long fastestNanos) {
        if (firstRead == Stamps.NEVER) {
            firstRead = readNanos;
        }
        if (rttMicros >= 0) {
            least = Math.min(least, rttMicros * 1_000L);
        }
        if (writtenNanos != Stamps.NEVER) {
            least = Math.min(least, readNanos - writtenNanos + AT_ONCE_NANOS);
        }
        shown = least != Long.MAX_VALUE && least >= NEAREST_NANOS && fastestNanos <= least
                && readNanos - firstRead >= NEW_NANOS;
    }

    boolean shown() {
        return shown;
    }
}
