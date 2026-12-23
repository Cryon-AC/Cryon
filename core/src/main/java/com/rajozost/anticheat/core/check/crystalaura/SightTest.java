package com.rajozost.anticheat.core.check.crystalaura;

import com.rajozost.anticheat.core.version.TickGrid;

import java.util.Arrays;

/**
 * Does the player's next click wait for something it can only have seen a moment ago?
 *
 * <p>An episode starts with a click of the player's (tick {@code P}) that makes the server do something, which the client
 * sees in tick {@code V}: a crystal appears, or is gone. The player's next click of the other kind comes in tick
 * {@code C}. A hand needs three ticks ({@link #REACTION}) to answer to what it sees; a click before that was already on
 * its way, so whether the client saw the change after 2 ticks or after 3 cannot have moved it. A module clicks when the
 * change arrives, plus its delay, random or not.
 *
 * <p>So an episode whose sight took another number of ticks than its neighbours' is compared with them: did its click
 * come later than theirs if its sight did, sooner if its sight did? Clicks are counted from {@code P}, up to two ticks
 * after the earlier sight; later ones count as "not yet". For a hand the episode is one of the group like any other,
 * whatever its rhythm, its spread and its ping, so the place its click takes in the group is a matter of chance. With
 * {@code w} the number of clicks in the group on the wrong side of a click, {@code (w + s) / mean(w + s)} has a mean of 1
 * (an e-value, for any {@code s > 0}): for {@link #KEPT} equal clicks and one apart it is up to {@value #KEPT}, with a
 * chance of 1 in {@value #KEPT}. A module gets the high end nearly every time.
 *
 * <p>What a hand and the network do share is the client's own tick: one that a frame delayed holds more clicks and more
 * packets. A neighbour counts only if the ticks that decide between the two sights ended no later, counted from
 * {@code P}, in the episode with the earlier one ({@link #SLACK_MICROS}). {@link #SHARED} is above what is left of it.
 *
 * <p>The logarithms go to {@code Evidence} (each episode is used once). O(episodes) per click and tick, no allocation.
 */
final class SightTest {

    /** The first tick after the sight in which a hand's click can be an answer to it (100 ms and more). */
    static final int REACTION = 3;
    /** Longest time to sight that is followed, in ticks. */
    static final int LONGEST = 14;
    private static final int EPISODES = 16;
    /** Ticks followed from the start: to the sight and {@code REACTION - 1} more. */
    private static final int OFFSETS = LONGEST + REACTION;
    private static final int NEVER = Integer.MAX_VALUE;
    private static final int SLACK_MICROS = 5_000;
    /** Neighbours: the last episodes without a group, at most this many ticks before. */
    private static final int NEIGHBOURS = 400;
    private static final int KEPT = 16;

    /** Weight of a click on the right side, as a share of the group. */
    private static final double FLOOR = 0.05D;
    /** Log of the most a hand's mean value can be above 1 through the ticks it shares with the network. */
    static final double SHARED = Math.log(1.15D);

    // Episodes: start tick (0: free), key, clicks that could have caused the change, its transaction, the next click.
    private final long[] start = new long[EPISODES];
    private final long[] key = new long[EPISODES];
    private final int[] causes = new int[EPISODES];
    private final long[] sentSeq = new long[EPISODES];
    private final long[] click = new long[EPISODES];
    private int next;

    // The last judged episodes without a group: start tick, ticks to the sight and to the click, and the arrival of
    // their ticks counted from the start's, in microseconds.
    private final long[] keptAt = new long[KEPT];
    private final int[] keptSight = new int[KEPT];
    private final int[] keptClick = new int[KEPT];
    private final int[][] keptOffsets = new int[KEPT][OFFSETS];
    private int keptNext;
    private int[] offsets = new int[OFFSETS];
    private final int[] groups = new int[LONGEST + 1];
    private final int[] clicks = new int[KEPT + 1];

    private long judged;
    private long followed;
    private long against;
    private int runFollowed;
    private int runAgainst;

    /** A click that makes the server change {@code k}, in the open tick. */
    void cause(TickGrid grid, long k) {
        for (int i = 0; i < EPISODES; i++) {
            if (start[i] != 0L && key[i] == k && sentSeq[i] < 0L) {
                causes[i]++;
                return;
            }
        }
        int i = next;
        next = (next + 1) % EPISODES;
        start[i] = grid.open();
        key[i] = k;
        causes[i] = 1;
        sentSeq[i] = -1L;
        click[i] = 0L;
    }

    /** The clicks on {@code k} so far cannot have caused what comes. */
    void forget(long k) {
        for (int i = 0; i < EPISODES; i++) {
            if (key[i] == k && sentSeq[i] < 0L) {
                start[i] = 0L;
            }
        }
    }

    /** The server writes the change of {@code k}, after transaction {@code seq}. */
    void sent(long k, long seq) {
        for (int i = 0; i < EPISODES; i++) {
            if (start[i] != 0L && key[i] == k && sentSeq[i] < 0L) {
                // Two clicks that may have caused it: the start is unknown.
                start[i] = causes[i] == 1 ? start[i] : 0L;
                sentSeq[i] = seq;
                return;
            }
        }
    }

    /** The tick {@code grid} just closed, with {@code clicks} in it. Returns the logarithms it gave, 0 for none. */
    double tick(TickGrid grid, TickClicks clicks) {
        long now = grid.last();
        double result = 0D;
        for (int i = 0; i < EPISODES; i++) {
            long p = start[i];
            if (p == 0L || p > now) {
                continue;
            }
            if (!grid.single(now) || now - p > LONGEST + REACTION) {
                start[i] = 0L;
                continue;
            }
            if (click[i] == 0L && now > p && clicks.meant(key[i])) {
                click[i] = now;
            }
            if (sentSeq[i] < 0L || now - p < REACTION) {
                continue;
            }
            // Judged once the two ticks after the sight are over: the sight itself was REACTION - 1 ticks ago.
            long sight = now - REACTION + 1L;
            if (grid.answered(sight) <= sentSeq[i]) {
                continue;
            }
            start[i] = 0L;
            // Seen in exactly this tick: the one before had not even answered the transaction before the change.
            if (sight - p <= LONGEST && grid.maybeAnswered(sight - 1L) < sentSeq[i]) {
                result += judge(grid, p, (int) (sight - p), click[i] == 0L ? NEVER : (int) (click[i] - p));
            }
        }
        return result;
    }

    private double judge(TickGrid grid, long p, int sight, int clicked) {
        judged++;
        long base = grid.arrived(p);
        for (int k = 1; k < sight + REACTION; k++) {
            offsets[k] = (int) ((grid.arrived(p + k) - base) / 1000L);
        }
        // The other sight most neighbours had.
        Arrays.fill(groups, 0);
        int other = 0;
        for (int i = 0; i < KEPT; i++) {
            if (neighbour(i, p, sight) && ++groups[keptSight[i]] > groups[other]) {
                other = keptSight[i];
            }
        }
        if (other == 0) {
            int i = keptNext;
            keptNext = (keptNext + 1) % KEPT;
            int[] free = keptOffsets[i];
            keptOffsets[i] = offsets;
            offsets = free;
            keptAt[i] = p;
            keptSight[i] = sight;
            keptClick[i] = clicked;
            return 0D;
        }
        int notYet = Math.min(sight, other) + REACTION;
        int size = 0;
        clicks[size++] = Math.min(clicked, notYet);
        for (int i = 0; i < KEPT; i++) {
            if (keptSight[i] == other && neighbour(i, p, sight)) {
                clicks[size++] = Math.min(keptClick[i], notYet);
                keptAt[i] = 0L;
            }
        }
        return decide(size, sight > other);
    }

    /** Kept episode {@code i} can be compared with the one that began in tick {@code p}, now in {@link #offsets}. */
    private boolean neighbour(int i, long p, int sight) {
        int other = keptSight[i];
        if (keptAt[i] == 0L || other == sight || p - keptAt[i] > NEIGHBOURS) {
            return false;
        }
        boolean first = sight < other;
        int[] early = first ? offsets : keptOffsets[i];
        int[] late = first ? keptOffsets[i] : offsets;
        // The early sight's tick took the change in, the late one's last tick before did not.
        int k = Math.min(sight, other);
        int before = Math.min(Math.max(sight, other) - 1, k + REACTION - 1);
        return early[k] <= late[k] + SLACK_MICROS && early[before] <= late[before] + SLACK_MICROS;
    }

    /** {@code clicks[0]} against the {@code size - 1} others; {@code later}: its sight was later than theirs. */
    private double decide(int size, boolean later) {
        int own = 0;
        int all = 0;
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                boolean beats = later ? clicks[i] > clicks[j] : clicks[i] < clicks[j];
                all += beats ? 1 : 0;
                own += beats && i == 0 ? 1 : 0;
            }
        }
        if (all == 0) {
            return 0D;
        }
        double floor = FLOOR * (size - 1);
        double value = Math.log((own + floor) * size / (all + floor * size));
        if (value > 0D) {
            followed++;
            runFollowed++;
        } else {
            against++;
            runAgainst++;
        }
        return value - SHARED;
    }

    /** Nothing speaks against the hand any more. */
    void restart() {
        runFollowed = 0;
        runAgainst = 0;
    }

    /** Episodes with a certain sight. */
    long judged() {
        return judged;
    }

    /** Episodes with another sight than their neighbours whose click followed it, more than chance would have it. */
    long followed() {
        return followed;
    }

    long against() {
        return against;
    }

    /** The same since {@link #restart}. */
    int runFollowed() {
        return runFollowed;
    }

    int runAgainst() {
        return runAgainst;
    }
}
