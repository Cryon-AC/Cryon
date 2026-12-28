package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * FakeLagA: the client's own packets held back while fighting. A stall is a gap in the flying packets of
 * {@value #STALL_GAP_MS} to {@value #MAX_STALL_GAP_MS} ms that ends in a burst with late answers; {@link FightHolds} says
 * if there are too many in combat. Longer gaps are freezes, left to the timer checks.
 *
 * <p>A client answers whatever waits at the start of a frame, before the frame's ticks. One that froze therefore gives
 * every answer the freeze delayed in one row, and an outage both ways brings the held ticks before the late answers.
 * Packets held on the way out come in the order they were written, tick by tick: a stall is a hold only if its late
 * answers come in {@value #HELD_ROWS}+ rows with a flying packet between them.
 *
 * <p>A line with jitter and lost packets stalls like that by itself, and a short calm may not show how often. So a hold in
 * a fight must be longer than what this line does while the player is calm ({@link PlayerContext#calmAllowanceNanos}), and
 * one that stalls longer than {@value #OUTBOUND_EXCESS_MS} ms then is taken to go beyond that {@link #BAD_LINE_RATE} times
 * a second at least, seen or not. Out of combat every stall counts: the allowance shrinks again while the line stays bad.
 */
final class OutboundStalls {

    static final int OUTBOUND_EXCESS_MS = 150;
    static final int STALL_GAP_MS = 150;
    static final int MAX_STALL_GAP_MS = 2000;
    static final double FAKELAG_RATIO = 2.5D;
    static final int HELD_ROWS = 2;
    /** The allowance is about the slowest second of ten calm ones: a few seconds of the last sixty go beyond it. */
    static final double BAD_LINE_RATE = 1.0D / 15.0D;
    /** How long after a stall its late answers are read, at most: a flush may reach the server in several parts. */
    static final long LATE_READ_NANOS = 250_000_000L;

    private final SubCheck check;
    private final LagLine line;
    private final FightHolds rate;

    // Stall waiting for the answers of its burst.
    private boolean stall;
    private long start;
    private long end;
    private long floor;
    private long maxRtt;
    /** Flying packets in the burst: the one that ended the gap and those within {@link LagLine#BURST_NANOS} of it. */
    private int ticks;
    /**
     * The client skips idle ticks ({@link PlayerContext#skipsTicks}): a gap may be a span in which it neither moved nor
     * turned, which ends with one packet; only a burst of two or more held ticks shows a hold.
     */
    private boolean skips;
    /** Rows of late answers with a flying packet between them, and whether one came since the last flying packet. */
    private int rows;
    private boolean lateSinceFlying;

    OutboundStalls(SubCheck check, LagLine line, FightHolds rate) {
        this.check = check;
        this.line = line;
        this.rate = rate;
    }

    void onAnswer(PlayerContext player, long nanos, long rttNanos, long lineFloor) {
        if (stall) {
            stallAnswer(player, nanos, rttNanos);
        }
        if (!stall) {
            lateSinceFlying |= late(rttNanos - lineFloor);
        }
    }

    /** Before {@link LagLine#onTick}. */
    void onTick(PlayerContext player, long nanos, long lineFloor) {
        long gap = nanos - line.lastFlying;
        if (stall && (nanos - end > LATE_READ_NANOS || gap >= STALL_GAP_MS * MS)) {
            finish(player);
        } else if (stall) {
            ticks += nanos - end <= BURST_NANOS ? 1 : 0;
            rows += lateSinceFlying ? 1 : 0;
        }
        if (!stall && line.lastFlying >= 0 && gap >= STALL_GAP_MS * MS && gap <= MAX_STALL_GAP_MS * MS
                && line.judged()) {
            stall = true;
            ticks = 1;
            skips = player.skipsTicks();
            start = line.lastFlying;
            end = nanos;
            floor = lineFloor;
            // Answers that arrived in the same burst just before this flying packet.
            maxRtt = line.recentRtt(nanos - MS);
            rows = lateSinceFlying ? 1 : 0;
        }
        lateSinceFlying = false;
    }

    /** True if a packet arriving now is in the burst of a stall. */
    boolean inBurst(long nanos) {
        return stall && nanos - end <= BURST_NANOS;
    }

    /** An answer after a stall. The first that was not held up ends the reading: answers come in order. */
    private void stallAnswer(PlayerContext player, long nanos, long rttNanos) {
        boolean late = late(end - (nanos - rttNanos) - floor);
        if (!inBurst(nanos) && (!late || nanos - end > LATE_READ_NANOS)) {
            finish(player);
            return;
        }
        lateSinceFlying |= late;
        if (inBurst(nanos)) {
            maxRtt = Math.max(maxRtt, rttNanos);
        }
    }

    /** True if an answer that waited this long beyond the floor was held up: longer than this player's usually do. */
    private boolean late(long excess) {
        return excess > InboundHolds.LINE_MIN_MS * MS + 2.0D * line.usualExcess;
    }

    private void finish(PlayerContext player) {
        stall = false;
        rows += lateSinceFlying ? 1 : 0;
        long excess = maxRtt - floor;
        long least = Math.round(check.settings().margin * MS);
        if (skips && ticks < 2 || excess <= OUTBOUND_EXCESS_MS * MS + least) {
            return;
        }
        // All late answers in one frame: a freeze, which never fails and says nothing about the line.
        boolean proven = rows >= HELD_ROWS;
        if (!rate.inCombat(start)) {
            if (proven) {
                rate.addCalm();
            }
            return;
        }
        long calm = player.calmAllowanceNanos(end, floor);
        if (excess <= calm + least) {
            return;
        }
        check.judged++;
        if (!proven) {
            return;
        }
        int recent = rate.addCombat(end);
        if (rate.tooOften(recent, calm > OUTBOUND_EXCESS_MS * MS ? BAD_LINE_RATE : 0.0D)) {
            // Every failed hold is reported; only confirmed ones count as violations for punishment.
            check.failWeighted(player, FightHolds.weight(excess), excess / 1e6, String.format(
                    "%.0fms without ticks, then a burst with answers %.0fms above the %.0fms floor, %d combat holds in"
                            + " %ds", (end - start) / 1e6, excess / 1e6, floor / 1e6, recent, FightHolds.WINDOW_SECONDS));
        }
    }
}
