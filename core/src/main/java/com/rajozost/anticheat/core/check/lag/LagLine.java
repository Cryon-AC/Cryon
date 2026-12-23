package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * What the lag checks read from one connection: its answers and their floor, its flying packets, and when the player
 * fought. {@link LagChecks} writes it; the checks only read it. O(1) per packet, no allocation.
 */
final class LagLine {

    static final long MS = 1_000_000L;
    static final long TICK_NANOS = 50_000_000L;
    /** The lag checks judge round trips against the fastest one of this many seconds. */
    static final int FLOOR_WINDOW_SECONDS = 30;
    /** Above this floor the checks abstain: the shape of a hold cannot be told from the line's jitter. */
    static final int MAX_FLOOR_MS = 80;
    /** A client whose flying packets come at least this often ticks smoothly. */
    static final int SMOOTH_GAP_MS = 110;
    /** Answers that arrive this long after the end of a stall still belong to its burst. */
    static final long BURST_NANOS = 20_000_000L;
    /** Weight of a new answer in {@link #usualExcess}. */
    private static final double USUAL_WEIGHT = 1.0D / 64.0D;
    /** Answers {@link #meanExcess} averages over: 9 s of three per tick, so that it does not follow single spikes. */
    private static final int MEAN_ANSWERS = 512;
    private static final long FLOOR_WINDOW_NANOS = FLOOR_WINDOW_SECONDS * 1_000_000_000L;
    private static final int FLOOR_CAPACITY = 2048;
    private static final int FLYING_CAPACITY = 128;
    private static final int RECENT_CAPACITY = 128;
    /** Answers of a burst read for its longest round trip. */
    private static final int BURST_ANSWERS = 32;
    private static final int ATTACK_CAPACITY = 16;

    // Round trips in arrival order, kept as a monotonic deque: the head is the minimum of the window.
    private final long[] floorNanos = new long[FLOOR_CAPACITY];
    private final long[] floorRtt = new long[FLOOR_CAPACITY];
    private int floorHead;
    private int floorSize;

    // Recent answers (the floor deque drops slow ones), to read the round trips of a burst and, for a client that skips
    // idle ticks (PlayerContext.skipsTicks), as signs that it ran: standing still without turning it sends no tick.
    private final long[] recentNanos = new long[RECENT_CAPACITY];
    private final long[] recentRtts = new long[RECENT_CAPACITY];
    private int recentCount;

    // Recent flying packet arrival times, to judge whether the uplink was smooth during an inbound hold.
    private final long[] flyings = new long[FLYING_CAPACITY];
    /** Per flying packet: an answer came between the one before and it, so it is from a later frame. */
    private final boolean[] flyingAfterAnswer = new boolean[FLYING_CAPACITY];
    private boolean answerSinceFlying;
    private int flyingCount;
    long lastFlying = -1;

    long lastAttack = Long.MIN_VALUE;
    /** Arrival of the last own attack or knockback, or {@code Long.MIN_VALUE}. */
    long lastCombat = Long.MIN_VALUE;

    // Recent attack arrivals.
    private final long[] attacks = new long[ATTACK_CAPACITY];
    private int attackCount;

    /** How far above the floor this player's answers usually come (frames, jitter), without the held ones. */
    double usualExcess;
    /** The same over the last {@link #MEAN_ANSWERS} answers. */
    double meanExcess;
    private int meanCount;

    void onAttack(long nanos) {
        lastAttack = Math.max(lastAttack, nanos);
        lastCombat = Math.max(lastCombat, nanos);
        attacks[attackCount % ATTACK_CAPACITY] = nanos;
        attackCount++;
    }

    void onKnockback() {
        // Sent on the main thread between ticks; the last flying packet's arrival is close enough for a 10 s window.
        if (lastFlying >= 0) {
            lastCombat = Math.max(lastCombat, lastFlying);
        }
    }

    void onAnswer(long nanos, long rttNanos) {
        answerSinceFlying = true;
        recentNanos[recentCount % RECENT_CAPACITY] = nanos;
        recentRtts[recentCount % RECENT_CAPACITY] = rttNanos;
        recentCount++;
    }

    /** An answer that was not held came {@code excess} above the floor. */
    void onCalmAnswer(long excess) {
        usualExcess += (excess - usualExcess) * USUAL_WEIGHT;
        meanCount = Math.min(MEAN_ANSWERS, meanCount + 1);
        meanExcess += (excess - meanExcess) / meanCount;
    }

    void onTick(long nanos) {
        lastFlying = nanos;
        flyings[flyingCount % FLYING_CAPACITY] = nanos;
        flyingAfterAnswer[flyingCount % FLYING_CAPACITY] = answerSinceFlying;
        answerSinceFlying = false;
        flyingCount++;
    }

    /** Flying packets remembered. */
    int flyings() {
        return Math.min(flyingCount, FLYING_CAPACITY);
    }

    /** Arrival of the {@code k}th newest flying packet, from 1 to {@link #flyings}. */
    long flying(int k) {
        return flyings[(flyingCount - k) % FLYING_CAPACITY];
    }

    /** True if an answer came between that flying packet and the one before it. */
    boolean answeredBefore(int k) {
        return flyingAfterAnswer[(flyingCount - k) % FLYING_CAPACITY];
    }

    /** Answers remembered. */
    int answers() {
        return Math.min(recentCount, RECENT_CAPACITY);
    }

    /** Arrival of the {@code k}th newest answer, from 1 to {@link #answers}. */
    long answer(int k) {
        return recentNanos[(recentCount - k) % RECENT_CAPACITY];
    }

    /** True if a floor is known and low enough to judge holds against. */
    static boolean judged(long floor) {
        return floor >= 0 && floor <= MAX_FLOOR_MS * MS;
    }

    /** Arrival of the latest attack at or before {@code nanos}, or {@code Long.MIN_VALUE} if none is remembered. */
    long attackAtOrBefore(long nanos) {
        int n = Math.min(attackCount, ATTACK_CAPACITY);
        for (int k = 1; k <= n; k++) {
            long t = attacks[(attackCount - k) % ATTACK_CAPACITY];
            if (t - nanos <= 0) {
                return t;
            }
        }
        return Long.MIN_VALUE;
    }

    boolean attackedSince(long nanos) {
        return lastAttack != Long.MIN_VALUE && lastAttack - nanos >= 0;
    }

    /**
     * Largest gap between flying packets since {@code start}, or -1 if the ticks back to it are not remembered. For a
     * client that skips idle ticks ({@code skips}) the gap is between its answers and flying packets.
     */
    long maxGapSince(long start, long now, boolean skips) {
        int n = flyings();
        int answers = skips ? answers() : 0;
        // The gap still open counts too: a client at a low frame rate answers a frame's transactions just before that
        // frame's ticks, so its held answers end before the next tick arrives (4-15 FPS failed BacktrackA/B).
        long max = 0;
        long next = now;
        int answer = 1;
        for (int k = 1; k <= n; k++) {
            long t = flying(k);
            for (; answer <= answers; answer++) {
                long a = answer(answer);
                if (a - t <= 0) {
                    break;
                }
                max = Math.max(max, next - a);
                if (a - start < 0) {
                    return max;
                }
                next = a;
            }
            max = Math.max(max, next - t);
            if (k > 1 && t - start < 0) {
                return max;
            }
            next = t;
        }
        return -1;
    }

    void addFloorSample(long nanos, long rtt) {
        while (floorSize > 0 && floorRtt[(floorHead + floorSize - 1) % FLOOR_CAPACITY] >= rtt) {
            floorSize--;
        }
        if (floorSize == FLOOR_CAPACITY) {
            floorHead = (floorHead + 1) % FLOOR_CAPACITY;
            floorSize--;
        }
        int slot = (floorHead + floorSize) % FLOOR_CAPACITY;
        floorNanos[slot] = nanos;
        floorRtt[slot] = rtt;
        floorSize++;
    }

    /** Fastest round trip answered in the last {@link #FLOOR_WINDOW_SECONDS} s, or -1 without samples. */
    long floor(long now) {
        while (floorSize > 0 && now - floorNanos[floorHead] > FLOOR_WINDOW_NANOS) {
            floorHead = (floorHead + 1) % FLOOR_CAPACITY;
            floorSize--;
        }
        return floorSize == 0 ? -1 : floorRtt[floorHead];
    }

    /** Largest round trip among the recent answers that arrived at or after {@code since}, or 0. */
    long recentRtt(long since) {
        long max = 0;
        int n = Math.min(recentCount, BURST_ANSWERS);
        for (int k = 1; k <= n; k++) {
            int slot = (recentCount - k) % RECENT_CAPACITY;
            if (recentNanos[slot] - since < 0) {
                break;
            }
            max = Math.max(max, recentRtts[slot]);
        }
        return max;
    }
}
