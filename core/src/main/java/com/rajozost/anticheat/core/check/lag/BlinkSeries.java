package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MAX_FLOOR_MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.util.RecentTimes;

/**
 * BlinkF: full-burst stalls that are long too often for a line that loses packets. A segment lost twice stalls about
 * 2 x the floor + 500 ms, lost three times about 4 x the floor + 1100 ms, and most stalls of such a line are of one loss.
 * It fails the second stall over a minimum between the two, and the fourth that is longer than one loss makes it while
 * the server's packets were handled on time (steady blinks). Every Blink failure goes through {@link #fail}, because one
 * confirms a pair of stalls that waits for it. O(capacity) per stall, no allocation.
 */
final class BlinkSeries {

    static final int MIN_STALL_MS = 700;
    /** Above {@value LagLine#MAX_FLOOR_MS} ms the minimum grows by this much per ms of floor. */
    static final int STALL_PER_FLOOR = 3;
    static final int STALLS = 2;
    static final int WINDOW_SECONDS = 30;
    /**
     * What three losses stall: {@value #THRICE_PER_FLOOR} x the floor + this. A first pair of shorter ones may be one bad
     * moment of a line, so it is reported only once a third stall or another Blink failure says the same.
     */
    static final int THRICE_MS = 1100;
    static final int THRICE_PER_FLOOR = 4;
    /** Steady blinks: a stall of the floor + this is longer than one lost segment makes it, ... */
    static final int ABOVE_FLOOR_MS = 480;
    /** ... with this many answers in the burst, on time. */
    static final int ANSWERS = 5;
    static final int STEADY_STALLS = 4;
    static final int STEADY_WINDOW_SECONDS = 60;
    /**
     * Against random loss: of the full-burst stalls in the window at least half must be long, and so many that chance
     * brings them at most this often, if each were with the chance of a second or a third loss.
     */
    static final double CHANCE = 1e-3D;
    static final double TWICE_LOST = 0.15D;
    static final double THRICE_LOST = 0.02D;
    private static final int CAPACITY = 16;
    private static final int[] STEADY_NEED = fewestBeyondChance(TWICE_LOST, STEADY_STALLS);
    private static final int[] SLOW_NEED = fewestBeyondChance(THRICE_LOST, STALLS);
    private static final double FULL_WEIGHT_MS = 2000.0D;

    private final SubCheck check;
    private final LagLine line;

    /** Start of the recent full-burst stalls; which were long (steady blinks), and which over the minimum. */
    private final RecentTimes starts = new RecentTimes(CAPACITY);
    private final boolean[] steady = new boolean[CAPACITY];
    private final boolean[] over = new boolean[CAPACITY];
    /** The stalls in the window of steady blinks, and the long ones of them. */
    private int recent;
    private int recentSteady;

    /** The last stall over the minimum: its start (or -1), and whether it was longer than three losses make it. */
    private long lastOver = -1L;
    private long overBefore = -1L;
    private boolean lastSure;
    /** A Blink rule has failed since that stall. */
    private boolean failedSince;
    /** The failure of a series' first two stalls, reported with the next Blink failure (or null). */
    private Violation firstPair;

    // What add() found out about the last stall.
    private boolean repeated;
    private boolean steadyBlinks;
    private boolean onlyPair;

    BlinkSeries(SubCheck check, LagLine line) {
        this.check = check;
        this.line = line;
    }

    /** Remembers a stall that ended; {@link #judge} comes after the other Blink rules. */
    void add(BlinkStall stall) {
        repeated = false;
        steadyBlinks = false;
        onlyPair = false;
        if (!stall.floorKnown || !stall.brought(BlinkStalls.FULL_BURST_SHARE)) {
            return;
        }
        long own = stall.own();
        boolean isOver = own >= MIN_STALL_MS * MS + STALL_PER_FLOOR * Math.max(0L, stall.resend - MAX_FLOOR_MS * MS);
        boolean isSteady = own >= stall.resend + ABOVE_FLOOR_MS * MS && stall.handledOnTime()
                && stall.answers >= ANSWERS;
        int slot = starts.add(stall.start);
        over[slot] = isOver;
        steady[slot] = isSteady;
        recent = starts.within(stall.start, STEADY_WINDOW_SECONDS * SECOND);
        recentSteady = count(steady, recent);
        if (isOver) {
            repeated = lastOver >= 0 && stall.start - lastOver <= WINDOW_SECONDS * SECOND
                    && (stall.resendLow || overBeyondChance(stall.start));
            boolean sure = own >= THRICE_MS * MS + THRICE_PER_FLOOR * stall.resend;
            onlyPair = firstPair == null && !(sure && lastSure) && !failedSince;
            if (!repeated) {
                firstPair = null;
            }
            overBefore = lastOver;
            lastOver = stall.start;
            lastSure = sure;
            failedSince = false;
        }
        steadyBlinks = isSteady && beyondChance(recentSteady);
        onlyPair &= !steadyBlinks;
    }

    /** True if the stall failed and was reported; the first pair of a series waits for its report. */
    boolean judge(PlayerContext player, BlinkStall stall) {
        long stalled = stall.length();
        if (repeated) {
            String detail = String.format("%.0fms without ticks, then %d ticks at once, %.1fs after another such stall"
                            + " (%d of %d transactions on time)%s", stalled / 1e6, stall.ticks,
                    (stall.start - overBefore) / 1e9, stall.onTime, stall.answers, stall.pausedNote());
            if (onlyPair) {
                return deferPair(player, stalled, detail);
            }
            fail(player, check, stalled, detail);
            return true;
        }
        if (steadyBlinks) {
            fail(player, check, stalled, String.format(
                    "%.0fms without ticks, then %d ticks at once (%d of %d transactions on time); %d of the last %d"
                            + " stalls lasted over %.0fms, longer than a lost packet over %.0fms%s",
                    stalled / 1e6, stall.ticks, stall.onTime, stall.answers, recentSteady, recent,
                    stall.resend / 1e6 + ABOVE_FLOOR_MS, stall.resend / 1e6, stall.pausedNote()));
        }
        return steadyBlinks;
    }

    /** True if that many of the full-burst stalls in the window of steady blinks are more than random loss gives. */
    boolean beyondChance(int stalls) {
        return stalls >= STEADY_NEED[recent];
    }

    /** True if a stall that began at {@code start} is in that window. */
    boolean inWindow(long start) {
        return start - starts.get(recent) >= 0;
    }

    private boolean overBeyondChance(long start) {
        int stalls = starts.within(start, WINDOW_SECONDS * SECOND);
        return count(over, stalls) >= SLOW_NEED[stalls];
    }

    /** How many of the {@code newest} stalls are. */
    private int count(boolean[] are, int newest) {
        int n = 0;
        for (int k = 1; k <= newest; k++) {
            n += are[starts.slot(k)] ? 1 : 0;
        }
        return n;
    }

    /**
     * For n stalls (index) that are each long with {@code chance}: the fewest long ones, at least {@code atLeast} and
     * half of them, that come together at most {@link #CHANCE} of the time (n + 1: never enough).
     */
    private static int[] fewestBeyondChance(double chance, int atLeast) {
        int[] need = new int[CAPACITY + 1];
        for (int n = 0; n < need.length; n++) {
            need[n] = n + 1;
            double tail = 0.0D;
            // P(exactly k of n), added up from k = n down while the sum stays small enough.
            double exactly = Math.pow(chance, n);
            for (int k = n; k >= atLeast && 2 * k >= n && tail + exactly <= CHANCE; k--) {
                tail += exactly;
                need[n] = k;
                exactly *= k / (double) (n - k + 1) * (1.0D - chance) / chance;
            }
        }
        return need;
    }

    /** A failure of any Blink rule, by the length of its stall. */
    void fail(PlayerContext player, SubCheck failed, long stalled, String detail) {
        fail(player, failed, weight(stalled), stalled, detail);
    }

    /** The same with the rule's own weight. */
    void fail(PlayerContext player, SubCheck failed, double weight, long stalled, String detail) {
        failed.judged++;
        failedSince = true;
        if (firstPair != null) {
            if (line.lastFlying - lastOver <= WINDOW_SECONDS * SECOND && check.settings().enabled) {
                check.report(firstPair);
            }
            firstPair = null;
        }
        failed.failWeighted(player, weight, stalled / 1e6, detail);
    }

    private static double weight(long stalled) {
        return 1.0D + Math.min(1.0D, stalled / 1e6 / FULL_WEIGHT_MS);
    }

    /** The first two stalls of a series: a failure as any other, but its report waits ({@link #firstPair}). */
    private boolean deferPair(PlayerContext player, long stalled, String detail) {
        check.judged++;
        if (!check.settings().enabled) {
            return false;
        }
        Violation v = check.failDeferred(player, weight(stalled), stalled / 1e6, detail);
        if (v.confirmed) {
            check.report(v);
        } else {
            firstPair = v;
        }
        return v.confirmed;
    }
}
