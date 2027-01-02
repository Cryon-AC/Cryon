package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;
import static com.rajozost.anticheat.core.check.lag.LagLine.SMOOTH_GAP_MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.SocketAcks;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * BacktrackA: the server's packets held back while fighting, on a client that ticks smoothly. A hold is a run of answers
 * more than {@value #INBOUND_EXCESS_MS} ms above the floor; {@link FightHolds} says if there are too many in combat, and
 * {@link SteadyHolds} if there are too many equal ones.
 *
 * <p><b>Frames.</b> A client answers at the start of a frame, before the frame's ticks, so an answer can wait for a whole
 * frame, on top of the line's jitter ({@link #lineJitter}): that is no hold. What proves one is a tick that came after the
 * answer was due by more than that jitter, from a frame that ran without answering. Without it the hold only counts for a
 * client whose frames are shorter than a tick ({@link AnswerFrames}, and no stutter within a second), and only by as much
 * as it is longer than any tick gap beyond that jitter. See {@code docs/checks/backtrack-fakelag.md}.
 *
 * <p><b>The line.</b> A lost packet, and all behind it, reaches the player's machine only when the game answers it; what
 * a cheat holds, its machine has acknowledged long before ({@link SocketAcks}). So a hold is the line's if that machine
 * had its longest waiting packet so late that a frame explains what is left ({@link #onLine}).
 */
final class InboundHolds {

    static final int INBOUND_EXCESS_MS = 50;
    /** How many times more often than in calm play a player must hold packets in a fight, beyond chance. */
    static final double BACKTRACK_RATIO = 3.0D;
    /** The same for each packet sent, on a line where every lost one holds the answers ({@link LagLine#resendHolds}). */
    static final double LOSSY_RATIO = 2.0D;
    /**
     * Bounds of the line's jitter: what {@link #INBOUND_EXCESS_MS} leaves beyond a frame of half a tick, and what it is
     * while this player's calm answers are not known.
     */
    static final long LINE_MIN_MS = 25L;
    static final long LINE_MAX_MS = 50L;
    /** On a slow PC a frame's first tick follows its answers, and two of its ticks each other, by up to this long. */
    static final long FIRST_TICK_MS = 20L;
    static final long SAME_FRAME_MS = 30L;
    /** How long a client that ran two ticks in a frame counts as slow. */
    private static final long CATCH_UP_NANOS = 5L * SECOND;
    private static final long LONGEST_FRAME_NANOS = 100_000_000L;
    /**
     * A route that got longer lifts every answer to about {@link #INBOUND_EXCESS_MS}, and its jitter some of them over it:
     * a hold is also this much above the fastest answer since a second before it.
     */
    static final int ABOVE_RECENT_MS = 40;
    /** A machine acknowledges within this (Linux and Windows), and sooner when the game writes. */
    static final long DELAYED_ACK_MS = 40L;
    /** The line held what was not acknowledged this long before the answer, also where every frame is short. */
    static final long ON_LINE_MS = 20L;

    private final SubCheck check;
    private final LagLine line;
    private final FightHolds rate;
    private final SteadyHolds equal;
    private final HeldShare share;
    private final HeldHits heldHits;

    // Hold in progress.
    private boolean holding;
    private long start;
    private long maxExcess;
    private long excessBefore;
    private int answers;
    /** Arrival of this hold's first answer, and how long after it the last one came. */
    private long first;
    private long span;
    /** How long after one of the held answers was due a frame still began before it, at most. */
    private long overdue;
    private long lineJitter;
    /** The frame before one of the held answers ran several ticks. */
    private boolean severalTicks;
    /** The client ran a tick without one of them that its machine had. */
    private boolean unread;
    /** The transaction of this hold that waited longest, and when its answer arrived. */
    private long longest;
    private long longestAt;
    /** The view at the last tick. */
    private float yaw;
    private float pitch;
    /** When the last keep-alive was sent whose answer was held as well. */
    private long keepAliveHeld = Stamps.NEVER;
    /** The last flying packet that came as close behind another as the ticks of one frame do. */
    private long lastCatchUp = -1;
    private final AnswerFrames frames = new AnswerFrames();

    InboundHolds(SubCheck check, LagLine line, FightHolds rate, SteadyHolds equal, HeldShare share, HeldHits heldHits) {
        this.check = check;
        this.line = line;
        this.rate = rate;
        this.equal = equal;
        this.share = share;
        this.heldHits = heldHits;
    }

    /** Call for every answer, also those that are not judged. */
    void onFrame(long nanos) {
        frames.onAnswer(nanos);
    }

    void onTick(SelfState self, long nanos) {
        frames.onTick(nanos, self.yaw() != yaw || self.pitch() != pitch);
        yaw = self.yaw();
        pitch = self.pitch();
        if (line.lastFlying >= 0 && nanos - line.lastFlying <= SAME_FRAME_MS * MS) {
            lastCatchUp = nanos;
        }
    }

    /** A keep-alive was answered: on the network thread, so nothing in the game kept it waiting. */
    void onKeepAlive(PlayerContext player, long nanos, long rttNanos) {
        long floor = player.latency().floorNanos(nanos);
        if (floor >= 0 && rttNanos - floor > INBOUND_EXCESS_MS * MS) {
            keepAliveHeld = nanos - rttNanos;
        }
    }

    /** The floor is not known or too high to judge a hold. */
    void abort() {
        holding = false;
    }

    void onAnswer(PlayerContext player, long sequence, long nanos, long rttNanos, long floor) {
        long excess = rttNanos - floor;
        if (excess > INBOUND_EXCESS_MS * MS + Math.round(check.settings().margin * MS)) {
            held(player, sequence, nanos, rttNanos, floor);
            unread |= UnreadTicks.ranWithout(player.socket(), sequence);
            return;
        }
        line.onCalmAnswer(excess);
        if (!holding) {
            return;
        }
        holding = false;
        // A client that stalls itself (a frame hitch) delays its answers by as much as it delays its next flying
        // packet; only a hold clearly longer than any tick gap since it began was on the way in.
        boolean skips = player.skipsTicks();
        long gap = line.maxGapSince(start, nanos, skips);
        if (gap >= 0 && gap <= SMOOTH_GAP_MS * MS && maxExcess > gap - TICK_NANOS + INBOUND_EXCESS_MS * MS) {
            // A keep-alive waits for no tick.
            boolean waited = severalTicks && (keepAliveHeld == Stamps.NEVER || keepAliveHeld - start < 0);
            boolean full = waited && frames.full();
            boolean quick = waited && frames.quick();
            if (full || quick) {
                rate.settle(nanos, quick);
            }
            boolean known = !waited || quick || frames.turned();
            share.onHold(player, start, maxExcess, floor, known);
            if (maxExcess - excessBefore > ABOVE_RECENT_MS * MS) {
                boolean held = !full && heldBeyondFrame(nanos, gap, skips) && !onLine(player.socket(), gap);
                ended(player, nanos, floor, held, known);
            }
        }
    }

    private void held(PlayerContext player, long sequence, long nanos, long rttNanos, long floor) {
        if (!holding) {
            holding = true;
            start = nanos - rttNanos;
            maxExcess = 0;
            excessBefore = line.lowestRtt(start - SECOND) - floor;
            answers = 0;
            first = nanos;
            overdue = Long.MIN_VALUE;
            severalTicks = false;
            unread = false;
            long calm = player.calmAllowanceNanos(nanos, floor);
            lineJitter = calm < 0 ? LINE_MAX_MS * MS : Math.max(LINE_MIN_MS * MS, Math.min(LINE_MAX_MS * MS, calm));
        }
        long excess = rttNanos - floor;
        if (excess > maxExcess) {
            maxExcess = excess;
            longest = sequence;
            longestAt = nanos;
        }
        answers++;
        severalTicks |= frames.onHeld();
        span = nanos - first;
        if (line.lastFlying >= 0) {
            overdue = Math.max(overdue, excess - (nanos - frameStart(nanos, player.skipsTicks())));
        }
    }

    /**
     * A hold has ended. {@code proven}: false if the line or the client's own frames explain it. Such a hold never
     * fails, but it is still what this player's line and game do, so it counts for the calm rate and breaks a row of
     * equal holds. {@code known}: false if they may still turn out to. It counts once they do not
     * ({@link FightHolds#settle}).
     */
    private void ended(PlayerContext player, long nanos, long floor, boolean proven, boolean known) {
        if (!rate.inCombat(start)) {
            rate.addCalm();
            equal.addCalm(start, maxExcess, !frames.betweenTicks(lineJitter / 2, player.skipsTicks()));
            return;
        }
        equal.addCombat(start, maxExcess, answers, span, unread);
        check.judged++;
        if (!proven) {
            return;
        }
        if (!known) {
            rate.addUnsettled(nanos);
            return;
        }
        int recent = rate.addCombat(nanos);
        boolean steady = equal.row(floor) && equal.tooOften(floor);
        if (recent >= FightHolds.HOLDS_TO_FAIL && steady || tooOften(recent)) {
            // Every failed hold is reported; only confirmed ones count as violations for punishment.
            check.failWeighted(player, FightHolds.weight(maxExcess), maxExcess / 1e6, String.format(
                    "answers held %.0fms above the %.0fms floor with smooth ticks, %d combat holds in %ds%s",
                    maxExcess / 1e6, floor / 1e6, recent, FightHolds.WINDOW_SECONDS,
                    steady ? ", all of the same length" : "") + heldHits.note());
        }
    }

    /**
     * True if the player holds more often in fights than chance gives this line. Where every lost packet is a hold, a calm
     * of some seconds without one says little about it, and a server that sends more in a fight loses more there.
     */
    private boolean tooOften(int recent) {
        return line.resendHolds() ? rate.tooOftenOnBadLine(recent, LOSSY_RATIO * rate.busier(), 0.0D)
                : rate.tooOften(recent);
    }

    /**
     * True if the line held the packet that waited longest: the player's machine had it so late that the game held it for
     * no longer than the longest {@code gap} between two ticks, which is no hold.
     */
    private boolean onLine(SocketAcks socket, long gap) {
        long late = Math.max(ON_LINE_MS * MS, gap - DELAYED_ACK_MS * MS);
        return socket.acknowledgedBy(longestAt - late) < longest;
    }

    /** True if no frame of this client explains the hold that just ended. */
    private boolean heldBeyondFrame(long nanos, long gap, boolean skips) {
        if (overdue > lineJitter) {
            return true;
        }
        // Half the round trip's jitter is one way's.
        long together = lineJitter / 2;
        if (lastCatchUp >= 0 && nanos - lastCatchUp <= CATCH_UP_NANOS) {
            together = Math.max(together, FIRST_TICK_MS * MS);
        }
        if (maxExcess <= gap + lineJitter - LINE_MIN_MS * MS || !frames.betweenTicks(together, skips)) {
            return false;
        }
        long lately = line.maxGapSince(nanos - SECOND, nanos, skips);
        return lately >= 0 && lately <= TICK_NANOS + lineJitter;
    }

    /**
     * Arrival of the first flying packet of the last frame that ran a tick: a slow frame's ticks come one by one, with no
     * answer between them. For a client that skips idle ticks ({@code skips}) a later answer shows a frame as well, once
     * the line cannot have split it from the answer at {@code nanos}.
     */
    private long frameStart(long nanos, boolean skips) {
        long together = SAME_FRAME_MS * MS + (lineJitter - LINE_MIN_MS * MS) / 2;
        long start = line.lastFlying;
        for (int k = 1; k < line.flyings.size() && !line.answeredBefore(k); k++) {
            long before = line.flyings.get(k + 1);
            if (start - before > together || line.lastFlying - before > LONGEST_FRAME_NANOS) {
                break;
            }
            start = before;
        }
        for (int k = 1; skips && k <= line.answers.size() && line.answers.get(k) - start > 0; k++) {
            if (nanos - line.answers.get(k) > LINE_MAX_MS * MS) {
                return line.answers.get(k);
            }
        }
        return start;
    }
}
