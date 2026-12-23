package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;

/** BlinkD: stalls under a second that all last the same, as those of a blink with a fixed duration. */
final class EqualStalls {

    /**
     * BlinkD, E and F look at stalls whose burst brought {@value BlinkStalls#FULL_BURST_SHARE} of their ticks; BlinkD
     * at those under this. A frozen client catches up at most 10 ticks per frame, so a full burst after a long stall
     * means the ticks were written on time and held back somewhere: by the network (TCP retransmission) or by a cheat.
     */
    static final int BLINKD_MAX_STALL_MS = 1000;
    static final int BLINKD_WINDOW_SECONDS = 30;
    /**
     * BlinkD only counts stalls (under {@value #BLINKD_SPACED_MIN_STALL_MS} ms) that follow each other with at most
     * this much normal play between them: a blink set to a fixed duration restarts right after its flush, while TCP
     * retransmission timeouts (which can repeat a length) come with the loss bursts of a bad connection, not back to
     * back.
     */
    static final int BLINKD_CHAIN_GAP_MS = 3000;
    static final int BLINKD_CAPACITY = 16;
    /**
     * BlinkD: a blink set to a fixed duration under a second repeats its length (Slinky's "Maximum duration" 0.25-0.5
     * s, Blink in Vape's HitFlick). A full-burst stall of {@value #BLINKD_MIN_STALL_MS} ms up to
     * {@value #BLINKD_MAX_STALL_MS} ms fails when at least {@value #BLINKD_MATCHES} earlier ones in the same
     * back-to-back chain lasted the same within {@value #BLINKD_SPREAD_MS} ms. Lost uplink segments stall a low-ping
     * connection for a few hundred ms too, but their length follows the retransmission (fast retransmit after three
     * later segments, or a timeout): legit low-ping traces never show more than 2 matches in a chain at 8 ms, Slinky
     * 0.25 / 0.5 s 8-24. Clumsy lag of 150 ms+ with drops gives timeouts of ~400 ms that repeat as precisely as a blink
     * (17 matches), so above a floor of {@value LagLine#MAX_FLOOR_MS} ms only stalls of the floor +
     * {@value BlinkSeries#BLINKF_ABOVE_FLOOR_MS} ms or more count, longer than one loss makes them, and the equal ones
     * must be more than chance gives among all of the window (as in BlinkF: two losses in a row repeat a length too
     * when the round trip is steady). Not judged when an answer proved the silence (see BlinkB): a game that freezes or
     * runs at a few frames per second while tabbed out answers keep-alives and transactions during it.
     */
    static final int BLINKD_MIN_STALL_MS = 200;
    /**
     * BlinkD above a floor of {@value #BLINKD_NEAR_FLOOR_MS} ms: a stall must last the floor + this many ms. A lost
     * packet is sent again once three later ones have arrived: up to a tick of silence before it, three ticks and a
     * round trip, so a line that loses packets repeats that length for as long as it does. Nearer the server that is
     * under {@value #BLINKD_MIN_STALL_MS} ms.
     */
    static final int BLINKD_ABOVE_FLOOR_MS = 200;
    static final int BLINKD_NEAR_FLOOR_MS = 20;
    static final int BLINKD_MATCHES = 5;
    static final long BLINKD_SPREAD_MS = 8L;
    /**
     * BlinkD: a stall of at least this long needs no back-to-back chain, only {@value #BLINKD_MATCHES} equal ones
     * within {@value #BLINKD_SPACED_WINDOW_SECONDS} s. At a floor of {@value LagLine#MAX_FLOOR_MS} ms or less one lost
     * uplink segment stalls for one retransmission timeout (200 ms on Linux, 300 ms on Windows) plus the floor and a
     * tick: legit traces stall at most 345 ms. Longer needs the retransmission lost too, and then the doubled timeout
     * does not repeat a length to 8 ms five times in a minute. A blink of 0.6 s every 4 s leaves 3.4 s of play between
     * its holds, past {@value #BLINKD_CHAIN_GAP_MS} ms.
     */
    static final int BLINKD_SPACED_MIN_STALL_MS = 500;
    static final int BLINKD_SPACED_WINDOW_SECONDS = 60;

    private final LagRule rule;
    private final BlinkSeries series;
    // The recent stalls, newest at next - 1.
    private final long[] starts = new long[BLINKD_CAPACITY];
    private final long[] lengths = new long[BLINKD_CAPACITY];
    private int next;
    private int count;

    EqualStalls(LagRule rule, BlinkSeries series) {
        this.rule = rule;
        this.series = series;
    }

    /**
     * A full-burst stall under a second, at a low floor, that lasted as long as at least
     * {@value #BLINKD_MATCHES} earlier ones in the same back-to-back chain. O(capacity), no allocation.
     */
    void judge(PlayerContext player, BlinkStall stall) {
        if (!counts(stall)) {
            return;
        }
        long stalled = stall.length();
        boolean spaced = !stall.floorLow || stalled >= BLINKD_SPACED_MIN_STALL_MS * MS;
        long window = (spaced ? BLINKD_SPACED_WINDOW_SECONDS : BLINKD_WINDOW_SECONDS) * 1000L * MS;
        int matches = 0;
        int recentEqual = 1;
        long shortest = stalled;
        long longest = stalled;
        long chainStart = stall.start;
        for (int k = 1; k <= count; k++) {
            int at = Math.floorMod(next - k, BLINKD_CAPACITY);
            if (stall.start - starts[at] > window
                    || !spaced && chainStart - (starts[at] + lengths[at]) > BLINKD_CHAIN_GAP_MS * MS) {
                break;
            }
            chainStart = starts[at];
            long length = lengths[at];
            if (Math.abs(length - stalled) <= BLINKD_SPREAD_MS * MS) {
                matches++;
                recentEqual += series.inWindow(starts[at]) ? 1 : 0;
                shortest = Math.min(shortest, length);
                longest = Math.max(longest, length);
            }
        }
        starts[next] = stall.start;
        lengths[next] = stalled;
        next = (next + 1) % BLINKD_CAPACITY;
        count = Math.min(BLINKD_CAPACITY, count + 1);
        // Above the low floors the equal ones must also stand out from all recent full-burst stalls (as in BlinkF).
        if (matches < BLINKD_MATCHES || !stall.floorLow && !series.beyondChance(recentEqual)) {
            return;
        }
        series.fail(player, rule, stalled, String.format(
                "%.0fms without ticks, then %d ticks at once; %d earlier stalls %s lasted the same (%.0f-%.0fms)",
                stalled / 1e6, stall.ticks, matches, spaced ? "of the last " + BLINKD_SPACED_WINDOW_SECONDS + "s"
                        : "in a row", shortest / 1e6, longest / 1e6));
    }

    private static boolean counts(BlinkStall stall) {
        // Any answer the server sent 100 ms+ into the silence that arrived before the burst means the client was still
        // reading and writing: a frozen game or one capped to a few frames per second while tabbed out (keep-alives on
        // the network thread, transactions at the start of each frame, before its ticks), or a Blink that lets
        // keep-alives through (BlinkB). A short blink that holds everything, and a lost uplink segment, never give one.
        long least = !stall.floorKnown || stall.floor <= BLINKD_NEAR_FLOOR_MS * MS ? BLINKD_MIN_STALL_MS * MS
                : stall.floor + (stall.floorLow ? BLINKD_ABOVE_FLOOR_MS : BlinkSeries.BLINKF_ABOVE_FLOOR_MS) * MS;
        return stall.length() >= least && stall.length() < BLINKD_MAX_STALL_MS * MS && stall.floorKnown
                && stall.proofSent < 0 && stall.brought(BlinkStalls.FULL_BURST_SHARE);
    }
}
