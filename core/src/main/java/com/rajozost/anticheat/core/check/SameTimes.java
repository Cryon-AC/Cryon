package com.rajozost.anticheat.core.check;

/**
 * Whether one window after another is used with the same times, in client ticks: from the moment it opened to the first
 * click, from click to click, and from the last click to the close (RefillD, ChestStealerE). A hand's way in and way out
 * differ every time, however even its clicks are, or those of a clicker it holds. See {@code docs/checks/refill.md}.
 *
 * <p>Network thread only, no allocation unless it reports.
 */
public final class SameTimes {

    /** Fewer clicks say little about their beat. */
    private static final int CLICKS = 3;
    /** A first click sooner than this many ticks may be two fingers one after the other: as even as a module's. */
    private static final int LOOKED = 4;
    /** Gaps up to this many ticks are as even with any clicker a hand holds: only the ends speak then. */
    private static final int CLICKER = 2;
    /** A step longer than this is no part of one go. */
    private static final int LONGEST = 40;

    private static final int EXACT = 0;
    private static final int NEAR = 1;
    /** Only the way in and the way out, whatever the clicks between: a module may wait longer for a far slot. */
    private static final int EXACT_ENDS = 2;
    private static final int NEAR_ENDS = 3;
    /** Shares of windows as the one before: a module's, and more than any hand's. */
    private static final double MODULE = 0.95D;
    private static final double HAND_EXACT = 0.35D;
    private static final double HAND_NEAR = 0.60D;
    private static final double HAND_EXACT_ENDS = 0.50D;
    private static final double HAND_NEAR_ENDS = 0.75D;

    private final Evidence evidence = new Evidence(4);
    /** Ticks to the first click and from click to click, equal every time; or all three steps within two ticks. */
    private final Band exactFirst = new Band(0);
    private final Band exactGap = new Band(0);
    private final Band exactClose = new Band(0);
    private final Band nearFirst = new Band(1);
    private final Band nearGap = new Band(1);
    private final Band nearClose = new Band(1);

    private int tick;
    /** The tick the window opened in, or -1 when none is judged. */
    private int opened = -1;
    private int first;
    private int last;
    private int clicks;
    private int shortest;
    private int longest;
    private int close;
    private int alike;

    public void tick() {
        tick++;
    }

    public void open() {
        opened = tick;
        clicks = 0;
        shortest = Integer.MAX_VALUE;
        longest = 0;
    }

    /** The window is not judged any more. */
    public void drop() {
        opened = -1;
    }

    public boolean judging() {
        return opened >= 0;
    }

    public void click() {
        if (clicks++ == 0) {
            first = tick - opened;
        } else {
            shortest = Math.min(shortest, tick - last);
            longest = Math.max(longest, tick - last);
        }
        last = tick;
    }

    /** The client closed the window. @return {@link Evidence#settle()} */
    public int close() {
        boolean counts = opened >= 0 && clicks >= CLICKS && first >= LOOKED && first <= LONGEST && longest <= LONGEST
                && tick - last <= LONGEST;
        opened = -1;
        if (!counts) {
            return 0;
        }
        close = tick - last;
        // Every band takes every window.
        boolean firstExact = exactFirst.takes(first, first);
        boolean gapsExact = exactGap.takes(shortest, longest);
        boolean closeExact = exactClose.takes(close, close);
        boolean gapsNear = nearGap.takes(shortest, longest);
        boolean endsNear = nearFirst.takes(first, first) & nearClose.takes(close, close);
        alike = endsNear || firstExact && gapsExact ? alike + 1 : 0;
        if (longest > CLICKER) {
            add(EXACT, firstExact && gapsExact, HAND_EXACT);
            add(NEAR, endsNear && gapsNear, HAND_NEAR);
        }
        add(EXACT_ENDS, firstExact && closeExact, HAND_EXACT_ENDS);
        add(NEAR_ENDS, endsNear, HAND_NEAR_ENDS);
        return evidence.settle();
    }

    private void add(int kind, boolean same, double hand) {
        evidence.add(kind, same ? Math.log(MODULE / hand) : Math.log((1D - MODULE) / (1D - hand)));
    }

    /** {@code what}: "refills" or "chests". */
    public String detail(String what) {
        return String.format("%d %s in a row with the same times: first click after %d ticks, then one every %d-%d, closed"
                + " after %d", alike, what, first, shortest, longest, close);
    }

    public double evidence() {
        return evidence.value();
    }

    /** The values of all windows since the last one apart, never more than {@link #width} ticks from each other. */
    private static final class Band {

        private final int width;
        private int low = Integer.MAX_VALUE;
        private int high = Integer.MIN_VALUE;

        private Band(int width) {
            this.width = width;
        }

        /** False when {@code from} to {@code to} does not fit, and the band starts over with them. */
        private boolean takes(int from, int to) {
            int least = Math.min(low, from);
            int most = Math.max(high, to);
            boolean fits = high >= low && most - least <= width;
            low = fits ? least : from;
            high = fits ? most : to;
            return fits;
        }
    }
}
