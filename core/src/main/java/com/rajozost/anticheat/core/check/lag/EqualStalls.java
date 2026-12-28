package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.RecentTimes;

/**
 * BlinkD: stalls under a second that all last the same, as those of a blink with a fixed duration. A full-burst stall
 * fails when at least {@value #MATCHES} earlier ones ({@value #ONE_LOSS_MATCHES} if one lost packet lasts as long) lasted
 * the same within {@value #SPREAD_MS} ms: short ones back to back (a blink restarts right after its flush; what a line
 * repeats comes with its loss bursts), longer ones anywhere in the window. O(capacity), no allocation.
 */
final class EqualStalls {

    static final int MIN_STALL_MS = 200;
    static final int MAX_STALL_MS = 1000;
    static final int MATCHES = 5;
    /**
     * A stall no longer than the floor + {@value #ONE_LOSS_MS} ms may be one lost packet's, and a line that loses 4-5 % of
     * them on a steady round trip repeats those: more of them must be equal.
     */
    static final int ONE_LOSS_MS = 240;
    static final int ONE_LOSS_MATCHES = 8;
    static final long SPREAD_MS = 8L;
    static final int WINDOW_SECONDS = 30;
    /** Back to back: at most this much normal play between two of them. */
    static final int CHAIN_GAP_MS = 3000;
    /**
     * Above a floor of {@value #NEAR_FLOOR_MS} ms a stall must last the floor + this: a lost packet is sent again once
     * three later ones have arrived, so a line that loses packets repeats a tick, three ticks and a round trip.
     */
    static final int ABOVE_FLOOR_MS = 200;
    static final int NEAR_FLOOR_MS = 20;
    /** From here a low floor's stall is a retransmission lost too, which does not repeat a length: no chain needed. */
    static final int SPACED_MIN_STALL_MS = 500;
    static final int SPACED_WINDOW_SECONDS = 60;
    private static final int CAPACITY = 16;

    private final SubCheck check;
    private final BlinkSeries series;
    private final RecentTimes starts = new RecentTimes(CAPACITY);
    private final long[] lengths = new long[CAPACITY];

    EqualStalls(SubCheck check, BlinkSeries series) {
        this.check = check;
        this.series = series;
    }

    /** Remembers the stall. True if it failed. */
    boolean judge(PlayerContext player, BlinkStall stall) {
        if (!counts(stall)) {
            return false;
        }
        long stalled = stall.length();
        boolean spaced = !stall.resendLow || stalled >= SPACED_MIN_STALL_MS * MS;
        int recent = starts.within(stall.start, (spaced ? SPACED_WINDOW_SECONDS : WINDOW_SECONDS) * SECOND);
        int matches = 0;
        int recentEqual = 1;
        long shortest = stalled;
        long longest = stalled;
        long chainStart = stall.start;
        for (int k = 1; k <= recent; k++) {
            long start = starts.get(k);
            long length = lengths[starts.slot(k)];
            if (!spaced && chainStart - (start + length) > CHAIN_GAP_MS * MS) {
                break;
            }
            chainStart = start;
            if (Math.abs(length - stalled) <= SPREAD_MS * MS) {
                matches++;
                recentEqual += series.inWindow(start) ? 1 : 0;
                shortest = Math.min(shortest, length);
                longest = Math.max(longest, length);
            }
        }
        lengths[starts.add(stall.start)] = stalled;
        // Above the low floors the equal ones must also stand out from all recent full-burst stalls (as in BlinkF).
        int needed = stalled <= stall.resend + ONE_LOSS_MS * MS ? ONE_LOSS_MATCHES : MATCHES;
        if (matches < needed || !stall.resendLow && !series.beyondChance(recentEqual)) {
            return false;
        }
        return series.fail(player, check, stalled, String.format(
                "%.0fms without ticks, then %d ticks at once; %d earlier stalls %s lasted the same (%.0f-%.0fms)",
                stalled / 1e6, stall.ticks, matches, spaced ? "of the last " + SPACED_WINDOW_SECONDS + "s"
                        : "in a row", shortest / 1e6, longest / 1e6));
    }

    /**
     * Not one that an answer proved (BlinkB): a frozen game, or one at a few frames per second while tabbed out, answers
     * during the silence; a short blink that holds everything, or a lost uplink segment, never gives a proof. Nor one
     * without an answer among the burst's ticks: such a game writes them all before its frame's ticks, a hold keeps the
     * order.
     */
    private static boolean counts(BlinkStall stall) {
        long least = !stall.floorKnown || stall.resend <= NEAR_FLOOR_MS * MS ? MIN_STALL_MS * MS
                : stall.resend + (stall.resendLow ? ABOVE_FLOOR_MS : BlinkSeries.ABOVE_FLOOR_MS) * MS;
        return stall.length() >= least && stall.length() < MAX_STALL_MS * MS && stall.floorKnown
                && stall.answers > 0 && stall.proofSent < 0 && stall.brought(BlinkStalls.FULL_BURST_SHARE);
    }
}
