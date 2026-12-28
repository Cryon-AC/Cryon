package com.rajozost.anticheat.core.check.autoclicker;

/**
 * The gap between two clicks in client ticks, 0 for clicks of one tick. One of a 1.9+ client is known only to lie between
 * two lengths when skipped ticks may lie between its clicks ({@code TickSpans.skippedBeforeTick}). Filled again for every
 * gap.
 */
final class ClickInterval {

    /** Gaps longer than this end a click series; they are pauses, not intervals. */
    static final int MAX_TICKS = 20;

    /** The gap, at its shortest. */
    int ticks;
    /** The gap at its longest: {@link #MAX_TICKS} + 1 when it may be a pause. */
    int most;
    /** {@link TickAnchors#floorMs} before its first click: the time since it bounds the ticks it may lack. */
    int floor;
    /**
     * The click that ends it, and either of its clicks, came with clicks that {@code Clicks.clicksThisTick()} leaves out
     * (on a block, right after a release or a dig).
     */
    boolean mixed;
    boolean eitherMixed;
    /** The game read the mouse before each of its ticks ({@link MouseReads}): it is the clicker's gap, not the frames'. */
    boolean read;
    /** The server paused during it (of a longer gap, in its last {@link IntervalWindow#PAUSE_TICKS} ticks). */
    boolean stalled;

    ClickInterval of(int ticks, int most) {
        this.ticks = ticks;
        this.most = most;
        return this;
    }

    boolean known() {
        return ticks == most;
    }
}
