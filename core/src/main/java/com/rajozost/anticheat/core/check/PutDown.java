package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * Two clicks on different slots of the own inventory: the one that takes an item up and the one that puts it down. A mouse has
 * to get from one to the other in between; a module sends both at once, whatever it waited before. Packets that the line held back
 * arrive at once too, so the client must have ended no tick and answered nothing of the server's between them. A client that takes longer for a
 * frame than the hand for its way sends both clicks at once too: it answers two of the server's transactions, a tick apart,
 * at once as well, and says nothing then.
 *
 * <p>Give it every click of any window in its order. Network thread; no allocation.
 */
public final class PutDown {

    /** At once: 200 clicks a second; a hand's are in a frame that hangs. */
    private static final long AT_ONCE_NANOS = 5_000_000L;
    private static final double HAND = 0.02D;
    private static final double MODULE = 0.97D;
    /** Two answers of a client that draws ten frames a second and more: the server asks every 50 ms. */
    private static final long SPACED_NANOS = 20_000_000L;
    /** What such a move adds to the evidence for a module, and any other one. */
    public static final double AT_ONCE = Math.log(MODULE / HAND);
    public static final double APART = Math.log((1D - MODULE) / (1D - HAND));

    private static final long NONE = Long.MIN_VALUE;

    /** The last click if it counted and was on a slot of window 0 (NONE: it was not), and what the client had done by then. */
    private long taken = NONE;
    private int from;
    private long tick;
    private long acked;
    private long ticks;
    /** When the client last answered, and whether that was right after the time before. */
    private long answer = NONE;
    private boolean together;

    public void tick() {
        ticks++;
    }

    /** The client answered a transaction. */
    public void answered(long nanos) {
        together = answer != NONE && nanos - answer < SPACED_NANOS;
        answer = nanos;
    }

    /**
     * {@link #AT_ONCE} or {@link #APART} if this click may put down on its slot what the one before took up, else 0;
     * {@code moves}: it is of a kind that does.
     */
    public double click(PlayerContext player, int windowId, int slot, boolean moves, long nanos) {
        boolean normal = windowId == 0 && slot >= 0 && moves;
        long answered = player.latency().ackedSequence();
        double says = !normal || taken == NONE || slot == from ? 0D
                : nanos - taken > AT_ONCE_NANOS || ticks != tick || answered != acked ? APART : together ? 0D : AT_ONCE;
        taken = normal ? nanos : NONE;
        from = slot;
        tick = ticks;
        acked = answered;
        return says;
    }
}
