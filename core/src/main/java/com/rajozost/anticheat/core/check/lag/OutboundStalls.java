package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;

/**
 * FakeLagA: the client's own packets held back while fighting. A stall is a gap in the flying packets that ends in a
 * burst; {@link HoldRate} says if there are too many in combat.
 */
final class OutboundStalls {

    static final int OUTBOUND_EXCESS_MS = 150;
    static final int STALL_GAP_MS = 150;
    static final int MAX_STALL_GAP_MS = 2000;
    static final double FAKELAG_RATIO = 2.5D;
    /**
     * FakeLagA and frames (#456). A client answers whatever waits at the start of a frame, before the frame's ticks.
     * One that froze (a frame hitch) therefore gives every answer the freeze delayed in one row, with no flying packet
     * in between, and an outage both ways brings the held ticks before the late answers. Packets held on the way out
     * come in the order they were written, tick by tick. So a stall is a hold only if its late answers come in at least
     * this many rows with a flying packet between them. Late: due (sent + floor) before the stall ended by more than
     * {@value InboundHolds#LINE_MIN_MS} ms and twice what this player's answers usually take above the floor.
     */
    static final int HELD_ROWS = 2;
    /** How long after a stall its late answers are read, at most: a flush may reach the server in several parts. */
    static final long LATE_READ_NANOS = 250_000_000L;

    private final LagRule rule;
    private final LagLine line;
    private final HoldRate rate;

    // Stall waiting for the answers of its burst.
    private boolean stall;
    private long start;
    private long end;
    private long floor;
    private long maxRtt;
    /**
     * Flying packets in the stall's burst (the one that ended the gap and those within {@link LagLine#BURST_NANOS} of
     * it).
     */
    private int ticks;
    /**
     * The stall's client skips idle ticks (1.9+, {@link PlayerContext#skipsTicks}): a gap may be a span in which it
     * neither moved nor turned, which ends with one packet; only a burst of two or more held ticks shows a hold.
     */
    private boolean skips;
    /** The stall's rows of late answers with a flying packet between them (see {@link #HELD_ROWS}). */
    private int rows;
    /** An answer came late since the last flying packet. */
    private boolean lateSinceFlying;

    OutboundStalls(LagRule rule, LagLine line, HoldRate rate) {
        this.rule = rule;
        this.line = line;
        this.rate = rate;
    }

    /** {@code lineFloor}: before this answer. */
    void onAnswer(PlayerContext player, long nanos, long rttNanos, long lineFloor) {
        if (stall) {
            stallAnswer(player, nanos, rttNanos);
        }
        if (!stall) {
            lateSinceFlying |= lineFloor >= 0 && late(rttNanos - lineFloor);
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
                && LagLine.judged(lineFloor)) {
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
        boolean burst = nanos - end <= BURST_NANOS;
        boolean late = late(end - (nanos - rttNanos) - floor);
        if (!burst && (!late || nanos - end > LATE_READ_NANOS)) {
            finish(player);
            return;
        }
        lateSinceFlying |= late;
        if (burst) {
            maxRtt = Math.max(maxRtt, rttNanos);
        }
    }

    /** True if an answer that waited this long beyond the floor was held up (see {@link #HELD_ROWS}). */
    private boolean late(long excess) {
        return excess > InboundHolds.LINE_MIN_MS * MS + 2.0D * line.usualExcess;
    }

    private void finish(PlayerContext player) {
        stall = false;
        if (skips && ticks < 2) {
            return;
        }
        rows += lateSinceFlying ? 1 : 0;
        CheckSettings s = rule.settings();
        long excess = maxRtt - floor;
        if (excess <= OUTBOUND_EXCESS_MS * MS + Math.round(s.margin * MS)) {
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
        rule.seen++;
        if (!proven) {
            return;
        }
        int recent = rate.addCombat(end);
        if (!s.enabled || !rate.tooOften(recent, false)) {
            return;
        }
        // Every failed hold is reported; only confirmed ones count as violations for punishment.
        rule.fail(player, s, HoldRate.weight(excess), excess / 1e6, String.format(
                "%.0fms without ticks, then a burst with answers %.0fms above the %.0fms floor, %d combat holds in %ds",
                (end - start) / 1e6, excess / 1e6, floor / 1e6, recent, HoldRate.EPISODE_WINDOW_SECONDS));
    }
}
