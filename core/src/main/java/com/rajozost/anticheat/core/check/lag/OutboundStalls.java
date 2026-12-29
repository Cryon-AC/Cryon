package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Stamps;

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
 * <p>A line with jitter and lost packets stalls like that by itself, and a short calm may not show how often ({@link
 * #jittery}). There every stall in calm play counts, also one whose answers came in one row.
 *
 * <p>So does a line that died: the player's machine acknowledged nothing until the stall was over ({@link
 * com.rajozost.anticheat.core.latency.SocketAcks#silent}). Behind a client that holds its own packets it still does.
 * What dies on the way down in calm play counts there as well.
 */
final class OutboundStalls {

    static final int OUTBOUND_EXCESS_MS = 150;
    static final int STALL_GAP_MS = 150;
    static final int MAX_STALL_GAP_MS = 2000;
    static final double FAKELAG_RATIO = 2.5D;
    static final int HELD_ROWS = 2;
    /** Answers that usually come this far above the floor: a line with jitter. Frames alone make about 10 ms. */
    static final int JITTER_MS = 20;
    /** Stalls a second a bad line makes at least: one of its ten calm seconds is that late. */
    static final double BAD_LINE_RATE = 0.1D;
    /** The kernel is asked every 20 ms at best, so its silence ends up to this long before a dead line's stall does. */
    static final long KERNEL_LATE_NANOS = 40_000_000L;
    /**
     * A machine on a line that lives has acknowledged something a round trip and this long after the stall began: the
     * server writes within a tick, an acknowledgement waits up to 40 ms, and the kernel is asked 20 ms later.
     */
    static final long ACKNOWLEDGED_NANOS = 110_000_000L;
    /** How long a line that died once is a bad one: what the player's baseline remembers. */
    static final long DIED_NANOS = FightHolds.BASELINE_TAU_SECONDS * LagLine.SECOND;
    /**
     * {@link #FAKELAG_RATIO} on such a line. Lower, as the chance there already allows for a calm that showed too little: a
     * lag switch, used in fights only, is as silent as the line.
     */
    static final double DIED_RATIO = 1.25D;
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
    /** When something came again after the line was dead, or {@link Stamps#NEVER}. */
    private long died = Stamps.NEVER;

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
        long before = line.answers.size() > 1 ? line.answers.get(2) : nanos;
        if (nanos - before >= STALL_GAP_MS * MS && nanos - line.lastFlying < STALL_GAP_MS * MS
                && line.judged() && dead(player, before, nanos, lineFloor)) {
            diedOnTheWayDown(before, nanos);
        }
    }

    /**
     * The ticks went on and no answers came. A line that dies in calm play so dies on the way up as often, which a short
     * calm may not show; a lag switch that waits for a fight does neither.
     */
    private void diedOnTheWayDown(long from, long to) {
        died = to;
        if (!rate.inCombat(from)) {
            rate.addCalm();
        }
    }

    /** True if the kernel shows that the line was dead. Ask when something comes again: acknowledgements come with it. */
    private static boolean dead(PlayerContext player, long from, long to, long lineFloor) {
        long silence = to - KERNEL_LATE_NANOS;
        return silence - from >= lineFloor + ACKNOWLEDGED_NANOS && player.socket().silent(from, silence);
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
            if (dead(player, start, end, lineFloor)) {
                died = end;
            }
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
        if (skips && ticks < 2 || excess <= OUTBOUND_EXCESS_MS * MS + Math.round(check.settings().margin * MS)) {
            return;
        }
        boolean jittery = jittery(player);
        boolean badLine = jittery || diedLately();
        // All late answers in one frame: a freeze, which never fails and says nothing about a good line.
        boolean proven = rows >= HELD_ROWS;
        if (!rate.inCombat(start)) {
            if (proven || badLine) {
                rate.addCalm();
            }
            return;
        }
        check.judged++;
        if (!proven) {
            return;
        }
        int recent = rate.addCombat(end);
        if (jittery ? rate.tooOftenOnBadLine(recent, FAKELAG_RATIO, BAD_LINE_RATE)
                : badLine ? rate.tooOftenOnBadLine(recent, DIED_RATIO, 0.0D) : rate.tooOften(recent)) {
            // Every failed hold is reported; only confirmed ones count as violations for punishment.
            check.failWeighted(player, FightHolds.weight(excess), excess / 1e6, String.format(
                    "%.0fms without ticks, then a burst with answers %.0fms above the %.0fms floor, %d combat holds in"
                            + " %ds", (end - start) / 1e6, excess / 1e6, floor / 1e6, recent, FightHolds.WINDOW_SECONDS));
        }
    }

    /**
     * The line has jitter, and one of ten calm seconds has an answer as late as a stall's. A FakeLag that also holds in
     * calm play makes such seconds too, but on its good line the answers between its holds are on time.
     */
    private boolean jittery(PlayerContext player) {
        return line.meanExcess > JITTER_MS * MS && player.calmAllowanceNanos(end, floor) > OUTBOUND_EXCESS_MS * MS;
    }

    private boolean diedLately() {
        return died != Stamps.NEVER && end - died <= DIED_NANOS;
    }
}
