package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.FreezeDip;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What the lag checks read from one connection: its answers, its flying packets, and when the player fought.
 * {@link LagChecks} writes it; the checks only read it. O(1) per packet, no allocation.
 */
final class LagLine {

    static final long MS = 1_000_000L;
    static final long SECOND = 1_000_000_000L;
    static final long TICK_NANOS = 50_000_000L;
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
    /** A gap over this is not the line's jitter between two ticks. */
    private static final long LONG_GAP_NANOS = 75L * MS;
    private static final double GAP_WINDOW_NANOS = 500.0D * MS;
    /** Longer than a frame works on the packets of a freeze of half a second; after a longer one ticks are lost. */
    private static final long FRAME_WORK_NANOS = 50 * MS;
    /** Of the last half second, this much in such gaps: frames of two ticks or more. Lost packets make a third at most. */
    private static final double SLOW_SHARE = 0.6D;
    private static final int REMEMBERED = 128;
    /** Answers of a burst read for its longest round trip. */
    private static final int BURST_ANSWERS = 32;

    /**
     * The last answers: the round trips of a burst and, for a client that skips idle ticks
     * ({@link com.rajozost.anticheat.core.PlayerContext#skipsTicks}), signs that it ran.
     */
    final RecentTimes answers = new RecentTimes(REMEMBERED);
    private final long[] rtts = new long[REMEMBERED];
    final RecentTimes flyings = new RecentTimes(REMEMBERED);
    /** Per flying packet: an answer came between the one before and it, so it is from a later frame. */
    private final boolean[] afterAnswer = new boolean[REMEMBERED];
    private boolean answerSinceFlying;
    long lastFlying = -1;
    /** How much of the last time went by in gaps over {@link #LONG_GAP_NANOS}. */
    private double longGaps;

    final RecentTimes attacks = new RecentTimes(REMEMBERED);
    long lastAttack = Stamps.NEVER;
    /** Arrival of the last own attack or knockback, or {@link Stamps#NEVER}. */
    long lastCombat = Stamps.NEVER;

    /**
     * The last answer after a gap that may be a freeze of over 1 s, or -1. Up to 1.12.1 {@code Minecraft.Timer} forgets
     * such a gap: the frame after it answers what waited and runs no tick, the next one is due a tick's time later.
     */
    private long resumed = -1L;

    /** Moves of other entities the server sent, and with its own transactions what it had sent at the last tick. */
    private long moves;
    private long sent;

    /** How far above the floor this player's answers usually come (frames, jitter), without the held ones. */
    double usualExcess;
    /** The same over the last {@link #MEAN_ANSWERS} answers. */
    double meanExcess;
    private int meanCount;

    /**
     * The round trip a lost packet costs, at least and at most: of the player's own leg when a proxy sends it again
     * ({@link com.rajozost.anticheat.core.latency.ProxyLeg}), else the floor. Negative while the floor is not known.
     */
    long resendLeast = -1L;
    long resendMost = -1L;

    void onFloor(PlayerContext player, long floor) {
        resendLeast = player.leg().leastNanos(floor);
        resendMost = player.leg().mostNanos(floor);
    }

    /**
     * True if one lost packet holds the answers by itself, whichever it is: the server sends it again a round trip and a
     * quarter after it (RACK, RFC 8985). On a shorter line only the last one of a tick does, however many there are.
     */
    boolean resendHolds() {
        return 1.25D * resendLeast + usualExcess > InboundHolds.INBOUND_EXCESS_MS * MS;
    }

    /** True if the floor is known and the player's own line short enough to judge holds against. */
    boolean judged() {
        return judged(resendMost);
    }

    void onAttack(long nanos) {
        lastAttack = Math.max(lastAttack, nanos);
        lastCombat = Math.max(lastCombat, nanos);
        attacks.add(nanos);
    }

    void onKnockback() {
        // Sent on the main thread between ticks; the last flying packet's arrival is close enough for a 10 s window.
        if (lastFlying >= 0) {
            lastCombat = Math.max(lastCombat, lastFlying);
        }
    }

    void onEntityMove() {
        moves++;
    }

    /** At a client tick: how many packets the server sent since the last one, as far as moves and transactions tell. */
    long sentSinceTick(PlayerContext player) {
        long before = sent;
        sent = moves + player.latency().sentSequence();
        return sent - before;
    }

    void onAnswer(long nanos, long rttNanos) {
        answerSinceFlying = true;
        if (nanos - Math.max(lastFlying, answers.size() == 0 ? nanos : answers.get(1)) >= FreezeDip.GAP_NANOS) {
            resumed = nanos;
        }
        rtts[answers.add(nanos)] = rttNanos;
    }

    /** An answer that was not held came {@code excess} above the floor. */
    void onCalmAnswer(long excess) {
        usualExcess += (excess - usualExcess) * USUAL_WEIGHT;
        meanCount = Math.min(MEAN_ANSWERS, meanCount + 1);
        meanExcess += (excess - meanExcess) / meanCount;
    }

    void onTick(long nanos) {
        if (lastFlying >= 0) {
            long gap = nanos - lastFlying;
            longGaps += ((gap > LONG_GAP_NANOS ? 1.0D : 0.0D) - longGaps) * Math.min(1.0D, gap / GAP_WINDOW_NANOS);
        }
        lastFlying = nanos;
        afterAnswer[flyings.add(nanos)] = answerSinceFlying;
        answerSinceFlying = false;
    }

    /** True if an answer came between the {@code k}th newest flying packet and the one before it. */
    boolean answeredBefore(int k) {
        return afterAnswer[flyings.slot(k)];
    }

    /** True while the client draws a frame for every two ticks or more, as one with its window in the background may. */
    boolean slowFrames() {
        return longGaps > SLOW_SHARE;
    }

    /** True if a floor is known and low enough to judge holds against. */
    static boolean judged(long floor) {
        return floor >= 0 && floor <= MAX_FLOOR_MS * MS;
    }

    boolean attackedSince(long nanos) {
        return lastAttack != Stamps.NEVER && lastAttack - nanos >= 0;
    }

    /**
     * Largest gap between flying packets since {@code start}, or -1 if the ticks back to it are not remembered. For a
     * client that skips idle ticks ({@code skips}) the gap is between its answers and flying packets. The gap still open
     * counts too: a client at a low frame rate answers a frame's transactions just before that frame's ticks, so its held
     * answers end before the next tick arrives.
     */
    long maxGapSince(long start, long now, boolean skips) {
        return flyings.longestGap(start, now, skips ? answers : null);
    }

    /** Smallest round trip among the remembered answers that arrived at or after {@code since}, one at least. */
    long lowestRtt(long since) {
        return lowestRtt(since, Long.MAX_VALUE);
    }

    /** The same from {@code from} to {@code to}, or MAX_VALUE without any. */
    long lowestRtt(long from, long to) {
        long min = Long.MAX_VALUE;
        for (int k = 1; k <= answers.size() && answers.get(k) - from >= 0; k++) {
            if (answers.get(k) <= to) {
                min = Math.min(min, rtts[answers.slot(k)]);
            }
        }
        return min;
    }

    /**
     * When the last transaction was sent that the client answered in an earlier frame than the newest one: its answer had
     * come before the newest one was sent. -1 without one, or if one frame may have answered both: that of a client that
     * handles what comes while it works, on what had piled up in a freeze or, for longer, on a chunk or a new screen.
     */
    long sentToEarlierFrame(PlayerContext player) {
        boolean asTheyCome = Protocols.handlesPacketsAsTheyCome(player.protocol());
        long latest = answers.size() == 0 ? 0L : answers.get(1) - (asTheyCome ? FRAME_WORK_NANOS : 0L);
        for (int k = 2; k <= answers.size(); k++) {
            if (answers.get(k) - latest <= 0 && answers.get(k) - answers.get(1) + rtts[answers.slot(1)] <= 0) {
                boolean worked = asTheyCome && player.hadToLoad(player.latency().ackedSequence() - k);
                return worked ? -1L : answers.get(k) - rtts[answers.slot(k)];
            }
        }
        return -1L;
    }

    /** When the ticks of a client last began to be due that sends none since: its last one, or the end of a freeze. */
    long dueSince(int protocol) {
        return Protocols.steadyTimer(protocol) ? lastFlying : Math.max(lastFlying, resumed);
    }

    /** Largest round trip among the recent answers that arrived at or after {@code since}, or 0. */
    long recentRtt(long since) {
        long max = 0;
        for (int k = 1; k <= Math.min(answers.size(), BURST_ANSWERS) && answers.get(k) - since >= 0; k++) {
            max = Math.max(max, rtts[answers.slot(k)]);
        }
        return max;
    }
}
