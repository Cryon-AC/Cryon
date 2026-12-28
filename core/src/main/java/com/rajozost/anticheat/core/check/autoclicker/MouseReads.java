package com.rajozost.anticheat.core.check.autoclicker;

/**
 * Whether the ticks a frame makes up can hold a click. The game reads the mouse once a frame, before the frame's first
 * tick, so below 20 fps the ticks behind that one never have a click (every release), and the gaps between clicks come
 * out as whole frames. Such a tick arrives right behind the one before it, but so do ticks that the line held up: they
 * tell themselves apart by their clicks. No allocation.
 */
final class MouseReads {

    /** A tick this soon after the one before it ran in the same frame, or the line held one of them up. */
    private static final long SAME_FRAME_NANOS = 25_000_000L;
    /** The last such ticks between two clicks, and the most of them with a click if they are a frame's. */
    private static final int TICKS = 16;
    private static final int MOST_WITH_CLICK = 2;

    /** A bit for each of the last such ticks: set if it had a click. */
    private int clicked = (1 << TICKS) - 1;
    private long last;
    private boolean behind;
    /** Such ticks since the last click. */
    private int since;

    /** A tick ended. */
    void tick(long nanos) {
        behind = nanos - last < SAME_FRAME_NANOS;
        last = nanos;
        since += behind ? 1 : 0;
    }

    /** The tick had a click, the first since {@code gap} ticks: whether each of those ticks could have had it. */
    boolean click(long gap) {
        int unread = since - (behind ? 1 : 0);
        since = 0;
        if (gap > ClickInterval.MAX_TICKS) {
            return true; // a pause: its ticks without a click show nothing
        }
        clicked <<= Math.min(TICKS, unread);
        if (behind) {
            clicked = clicked << 1 | 1;
        }
        return unread == 0 || Integer.bitCount(clicked & (1 << TICKS) - 1) > MOST_WITH_CLICK;
    }
}
