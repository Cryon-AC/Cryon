package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * The click that puts an item down against the one that took it up, on another slot of the own inventory. A mouse has to get
 * from one to the other in between; a module sends both at once, whatever it waited before. Packets that the line held back
 * arrive at once too, so the client must have ended no tick and answered nothing of the server's between them.
 *
 * <p>Give it every click of any window in its order. Network thread; no allocation.
 */
public final class PutDown {

    /** At once, and how often a hand's two clicks are: 200 a second. */
    private static final long AT_ONCE_NANOS = 5_000_000L;
    private static final double HAND = 0.02D;
    private static final double MODULE = 0.97D;
    /** What such a move adds to the evidence for a module, and any other one. */
    public static final double AT_ONCE = Math.log(MODULE / HAND);
    public static final double APART = Math.log((1D - MODULE) / (1D - HAND));

    private static final int MODE_PICKUP = 0;
    private static final long NONE = Long.MIN_VALUE;

    /** The last click if it was a normal one on a slot of window 0 (NONE: it was not), and what the client had done by then. */
    private long taken = NONE;
    private int from;
    private long tick;
    private long acked;
    private long ticks;

    public void tick() {
        ticks++;
    }

    /** {@link #AT_ONCE} or {@link #APART} if this click may put down on its slot what the one before took up, else 0. */
    public double click(PlayerContext player, int windowId, int slot, int mode, long nanos) {
        boolean normal = windowId == 0 && slot >= 0 && mode == MODE_PICKUP;
        long answered = player.latency().ackedSequence();
        double says = !normal || taken == NONE || slot == from ? 0D
                : nanos - taken <= AT_ONCE_NANOS && ticks == tick && answered == acked ? AT_ONCE : APART;
        taken = normal ? nanos : NONE;
        from = slot;
        tick = ticks;
        acked = answered;
        return says;
    }
}
