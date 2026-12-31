package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * Whether one window after another is used with the same times: from the moment it opened to the first
 * click, from click to click, and from the last click to the close (RefillD, ChestStealerE). A hand's way in and way out
 * differ every time, however even its clicks are, or those of a clicker it holds. See {@code docs/checks/refill.md}.
 *
 * <p>Network thread only, no allocation unless it reports.
 */
public final class SameTimes {

    /** ms of a client tick. The times are ms: whole ticks, or by the clock for a client that sends none when it stands still. */
    private static final int TICK = 50;
    /** Fewer clicks say little about their beat. */
    private static final int CLICKS = 3;
    /** A first click sooner than this may be two fingers one after the other: as even as a module's. */
    private static final int LOOKED = 4 * TICK;
    /** Gaps shorter than this are as even with any clicker a hand holds: only the ends speak then. */
    private static final int CLICKER = 3 * TICK;
    /** A step longer than this is no part of one go. */
    private static final int LONGEST = 40 * TICK;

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

    /** Clicks a window needs to count. */
    private final int least;
    private final Evidence evidence = new Evidence(4);
    /** The first click and the clicks after it in the same tick every time; or all three steps within two ticks. */
    private final Band exactFirst = new Band(TICK - 1);
    private final Band exactGap = new Band(TICK - 1);
    private final Band exactClose = new Band(TICK - 1);
    private final Band nearFirst = new Band(2 * TICK - 1);
    private final Band nearGap = new Band(2 * TICK - 1);
    private final Band nearClose = new Band(2 * TICK - 1);

    private int ticks;
    /** When the window opened, or -1 when none is judged. */
    private long opened = -1L;
    private int first;
    private long last;
    private int clicks;
    private int shortest;
    private int longest;
    private int close;
    private int alike;

    public SameTimes(int least) {
        this.least = least;
    }

    public void tick() {
        ticks++;
    }

    private long now(PlayerContext player, long nanos) {
        return player.skipsTicks() ? nanos / 1_000_000L : (long) ticks * TICK;
    }

    public void open(PlayerContext player, long nanos) {
        opened = Math.max(0L, now(player, nanos));
        clicks = 0;
        shortest = Integer.MAX_VALUE;
        longest = 0;
    }

    /** The window is not judged any more. */
    public void drop() {
        opened = -1L;
    }

    public boolean judging() {
        return opened >= 0L;
    }

    public void click(PlayerContext player, long nanos) {
        long now = now(player, nanos);
        if (clicks++ == 0) {
            first = capped(now - opened);
        } else {
            shortest = Math.min(shortest, capped(now - last));
            longest = Math.max(longest, capped(now - last));
        }
        last = now;
    }

    private static int capped(long ms) {
        return (int) Math.min(ms, LONGEST + 1L);
    }

    /** The client closed the window. @return {@link Evidence#settle()} */
    public int close(PlayerContext player, long nanos) {
        close = capped(now(player, nanos) - last);
        boolean counts = opened >= 0L && clicks >= least && first >= LOOKED && first <= LONGEST && longest <= LONGEST
                && close <= LONGEST;
        opened = -1L;
        if (!counts) {
            return 0;
        }
        // Every band takes every window.
        boolean firstExact = exactFirst.takes(first, first);
        boolean gapsExact = clicks > 1 && exactGap.takes(shortest, longest);
        boolean closeExact = exactClose.takes(close, close);
        boolean gapsNear = clicks > 1 && nearGap.takes(shortest, longest);
        boolean endsNear = nearFirst.takes(first, first) & nearClose.takes(close, close);
        alike = endsNear || firstExact && gapsExact ? alike + 1 : 0;
        if (clicks >= CLICKS && longest >= CLICKER) {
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
        return String.format("%d %s in a row with the same times: first click after %d ms, then one every %d-%d, closed"
                + " after %d", alike, what, first, clicks > 1 ? shortest : 0, longest, close);
    }

    public double evidence() {
        return evidence.value();
    }

    /** The values of all windows since the last one apart, never more than {@link #width} ms from each other. */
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
