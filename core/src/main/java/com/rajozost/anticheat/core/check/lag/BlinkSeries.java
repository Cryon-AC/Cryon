package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MAX_FLOOR_MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.Violation;

/**
 * BlinkF: full-burst stalls that are long too often for a line that loses packets. Every Blink failure goes through
 * {@link #fail}, because one confirms a pair of stalls that waits for it.
 */
final class BlinkSeries {

    /**
     * BlinkF: a full-burst stall of {@value #BLINKF_MIN_STALL_MS} ms or more at a low floor, the
     * {@value #BLINKF_STALLS}th within {@value #BLINKF_WINDOW_SECONDS} s, of any length, with the server's packets
     * handled on time or not. A frozen client cannot bring a full burst (10 ticks per frame); at a low floor no legit
     * trace has a single full-burst stall this long (the longest are 680-850 ms at 160-315 ms floors, Clumsy lag). A
     * lost uplink segment needs three losses in a row to stall ~1 s; doing it twice in 30 s needs a connection that
     * barely works.
     */
    static final int BLINKF_MIN_STALL_MS = 700;
    static final int BLINKF_STALLS = 2;
    static final int BLINKF_WINDOW_SECONDS = 30;
    /**
     * BlinkF above {@value LagLine#MAX_FLOOR_MS} ms: the minimum grows by this much per ms of floor. A segment lost
     * twice stalls about 200 ms + the floor (three later segments and a round trip) + a retransmission timeout (the
     * floor + 200-300 ms), so ~2 x floor + 500 ms (legit traces: 750-850 ms at a 163 ms floor); the third loss waits
     * for a doubled timeout, ~4 x floor + 1100 ms. The minimum stays between the two at every floor, as 700 ms does at
     * 80.
     */
    static final int BLINKF_STALL_PER_FLOOR = 3;
    /**
     * BlinkF, the first two of a series: what a segment lost three times stalls, {@value #BLINKF_THRICE_PER_FLOOR} x
     * the floor + this many ms. Two shorter ones may be one bad moment of a line (a Wi-Fi outage of half a second holds
     * the uplink as long; the packet fuzzer's lines do it twice in 30 s once in 156 hours), so they fail but are not
     * reported before a third or another Blink failure says the same.
     */
    static final int BLINKF_THRICE_MS = 1100;
    static final int BLINKF_THRICE_PER_FLOOR = 4;
    /**
     * BlinkF, steady blinks: a stall of the floor + this many ms is longer than one lost segment makes it (legit traces
     * at floors of 160-340 ms: at most the floor + 407 ms). With the server's packets handled on time all through it,
     * the line was not down either. What is left is one segment lost at least twice while all else got through.
     */
    static final int BLINKF_ABOVE_FLOOR_MS = 480;
    /** BlinkF, steady blinks: answers in the burst that say the server's packets were handled on time. */
    static final int BLINKF_ANSWERS = 5;
    /**
     * BlinkF against random loss: a line that loses packets has mostly stalls of one loss, and only a share of them
     * (the loss rate) are lost again. So the long stalls are counted among all full-burst stalls of the last
     * {@value #BLINKF_RING} and must be so many that chance brings them at most {@value #BLINKF_CHANCE} of the time, if
     * each stall were long with a chance of {@value #BLINKF_TWICE_LOST} (steady blinks: at least
     * {@value #BLINKF_STEADY_STALLS} in {@value #BLINKF_STEADY_WINDOW_SECONDS} s) or over the minimum with a chance of
     * {@value #BLINKF_THRICE_LOST} (above a {@value LagLine#MAX_FLOOR_MS} ms floor, where every lossy line stalls
     * longer). At least half of them must be long at any rate: a line that drops 10 % of its packets loses more than
     * one again. A Blink of 0.6 s has no short stalls beside it.
     */
    static final int BLINKF_RING = 16;
    static final double BLINKF_CHANCE = 1e-3D;
    static final double BLINKF_TWICE_LOST = 0.15D;
    static final double BLINKF_THRICE_LOST = 0.02D;
    static final int BLINKF_STEADY_STALLS = 4;
    static final int BLINKF_STEADY_WINDOW_SECONDS = 60;
    /** BlinkF: how many of n (index) full-burst stalls must be long, and over the minimum above the low floors. */
    private static final int[] BLINKF_STEADY_NEED = fewestBeyondChance(BLINKF_TWICE_LOST, BLINKF_STEADY_STALLS);
    private static final int[] BLINKF_SLOW_NEED = fewestBeyondChance(BLINKF_THRICE_LOST, BLINKF_STALLS);
    private static final double BLINK_FULL_WEIGHT_MS = 2000.0D;

    private final LagRule rule;
    private final LagLine line;

    // Start of the recent full-burst stalls, newest at next - 1, and which were long (steady blinks) or over the
    // minimum.
    private final long[] starts = new long[BLINKF_RING];
    private final boolean[] steady = new boolean[BLINKF_RING];
    private final boolean[] over = new boolean[BLINKF_RING];
    private int next;
    private int count;
    /**
     * BlinkF: the full-burst stalls in the window of steady blinks, the start of the first and the long ones of them.
     */
    private int steadyOf;
    private long steadySince;
    private int steadyStalls;

    /** BlinkF: start of the last qualifying stall (or -1). */
    private long longStallStart = -1L;
    private long prevLongStall = -1L;
    /** BlinkF: the last qualifying stall was longer than three losses make it. */
    private boolean longStallSure;
    /** BlinkF: a Blink check has failed a stall since the last qualifying one began. */
    private boolean failedSinceLong;
    /** BlinkF: the failure of a series' first two stalls, reported with the next Blink failure (or null). */
    private Violation firstPair;

    // What add() found out about the last stall.
    private boolean repeated;
    private boolean steadyBlinks;
    private boolean onlyPair;

    BlinkSeries(LagRule rule, LagLine line) {
        this.rule = rule;
        this.line = line;
    }

    /** Remembers a stall that ended; {@link #judge} comes after the other Blink rules. O(capacity), no allocation. */
    void add(BlinkStall stall) {
        repeated = false;
        steadyBlinks = false;
        onlyPair = false;
        if (!stall.floorKnown || !stall.brought(BlinkStalls.FULL_BURST_SHARE)) {
            return;
        }
        long own = stall.own();
        boolean isOver = own >= BLINKF_MIN_STALL_MS * MS
                + BLINKF_STALL_PER_FLOOR * Math.max(0L, stall.floor - MAX_FLOOR_MS * MS);
        boolean isSteady = own >= stall.floor + BLINKF_ABOVE_FLOOR_MS * MS && stall.handledOnTime()
                && stall.answers >= BLINKF_ANSWERS;
        remember(stall.start, isOver, isSteady);
        if (isOver) {
            prevLongStall = longStallStart;
            repeated = longStallStart >= 0
                    && stall.start - longStallStart <= BLINKF_WINDOW_SECONDS * 1_000_000_000L
                    && (stall.floorLow || overBeyondChance(stall.start));
            boolean sure = own >= BLINKF_THRICE_MS * MS + BLINKF_THRICE_PER_FLOOR * stall.floor;
            onlyPair = firstPair == null && !(sure && longStallSure) && !failedSinceLong;
            if (!repeated) {
                firstPair = null;
            }
            longStallStart = stall.start;
            longStallSure = sure;
            failedSinceLong = false;
        }
        steadyBlinks = isSteady && beyondChance(steadyStalls);
        onlyPair &= !steadyBlinks;
    }

    void judge(PlayerContext player, BlinkStall stall) {
        long stalled = stall.length();
        if (repeated) {
            String detail = String.format("%.0fms without ticks, then %d ticks at once, %.1fs after another such stall"
                            + " (%d of %d transactions on time)%s", stalled / 1e6, stall.ticks,
                    (stall.start - prevLongStall) / 1e9, stall.onTime, stall.answers, stall.pausedNote());
            if (onlyPair) {
                deferPair(player, stalled, detail);
            } else {
                fail(player, rule, stalled, detail);
            }
        } else if (steadyBlinks) {
            fail(player, rule, stalled, String.format(
                    "%.0fms without ticks, then %d ticks at once (%d of %d transactions on time); %d of the last %d"
                            + " stalls lasted over %.0fms, longer than a lost packet at a %.0fms floor%s",
                    stalled / 1e6, stall.ticks, stall.onTime, stall.answers, steadyStalls, steadyOf,
                    stall.floor / 1e6 + BLINKF_ABOVE_FLOOR_MS, stall.floor / 1e6, stall.pausedNote()));
        }
    }

    /**
     * True if that many of the full-burst stalls in the window of the steady blinks are more than random loss gives.
     */
    boolean beyondChance(int stalls) {
        return stalls >= BLINKF_STEADY_NEED[steadyOf];
    }

    /** True if a stall that began at {@code start} is in that window. */
    boolean inWindow(long start) {
        return start - steadySince >= 0;
    }

    private void remember(long start, boolean isOver, boolean isSteady) {
        starts[next] = start;
        over[next] = isOver;
        steady[next] = isSteady;
        next = (next + 1) % BLINKF_RING;
        count = Math.min(BLINKF_RING, count + 1);
        steadyOf = 0;
        steadyStalls = 0;
        for (int k = 1; k <= count; k++) {
            int at = Math.floorMod(next - k, BLINKF_RING);
            if (start - starts[at] > BLINKF_STEADY_WINDOW_SECONDS * 1_000_000_000L) {
                break;
            }
            steadyOf++;
            steadySince = starts[at];
            steadyStalls += steady[at] ? 1 : 0;
        }
    }

    /** Above the low floors: too many stalls over the minimum among all of the window for random loss. */
    private boolean overBeyondChance(long start) {
        int of = 0;
        int stalls = 0;
        for (int k = 1; k <= count; k++) {
            int at = Math.floorMod(next - k, BLINKF_RING);
            if (start - starts[at] > BLINKF_WINDOW_SECONDS * 1_000_000_000L) {
                break;
            }
            of++;
            stalls += over[at] ? 1 : 0;
        }
        return stalls >= BLINKF_SLOW_NEED[of];
    }

    /**
     * For n stalls (index) that are each long with {@code chance}: the fewest long ones, at least {@code atLeast} and
     * half of them, that come together at most {@link #BLINKF_CHANCE} of the time (n + 1: never enough).
     */
    private static int[] fewestBeyondChance(double chance, int atLeast) {
        int[] need = new int[BLINKF_RING + 1];
        for (int n = 0; n < need.length; n++) {
            need[n] = n + 1;
            double tail = 0.0D;
            // P(exactly k of n), added up from k = n down while the sum stays small enough.
            double exactly = Math.pow(chance, n);
            for (int k = n; k >= atLeast && 2 * k >= n && tail + exactly <= BLINKF_CHANCE; k--) {
                tail += exactly;
                need[n] = k;
                exactly *= k / (double) (n - k + 1) * (1.0D - chance) / chance;
            }
        }
        return need;
    }

    /** A failure of any Blink rule. */
    void fail(PlayerContext player, LagRule failed, long stalled, String detail) {
        CheckSettings s = failed.settings();
        failed.seen++;
        failedSinceLong = true;
        if (firstPair != null) {
            if (line.lastFlying - longStallStart <= BLINKF_WINDOW_SECONDS * 1_000_000_000L
                    && rule.settings().enabled) {
                rule.report(firstPair);
            }
            firstPair = null;
        }
        if (s.enabled) {
            failed.fail(player, s, weight(stalled), stalled / 1e6, detail);
        }
    }

    private static double weight(long stalled) {
        return 1.0D + Math.min(1.0D, stalled / 1e6 / BLINK_FULL_WEIGHT_MS);
    }

    /** The first two stalls of a series: a failure as any other, but its report waits ({@link #firstPair}). */
    private void deferPair(PlayerContext player, long stalled, String detail) {
        CheckSettings s = rule.settings();
        rule.seen++;
        if (!s.enabled) {
            return;
        }
        Violation v = rule.failDeferred(player, s, weight(stalled), stalled / 1e6, detail);
        if (v.confirmed) {
            rule.report(v);
        } else {
            firstPair = v;
        }
    }
}
