package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;
import static com.rajozost.anticheat.core.check.lag.LagLine.SMOOTH_GAP_MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * BacktrackA: the server's packets held back while fighting, on a client that ticks smoothly. A hold is a run of answers
 * more than {@value #INBOUND_EXCESS_MS} ms above the floor; {@link FightHolds} says if there are too many in combat.
 *
 * <p><b>Steady holds.</b> A cheat holds for its delay every time, a bad connection for whatever the loss costs. When the
 * last {@value #STEADY_HOLDS} combat holds had {@value #STEADY_MIN_ANSWERS}+ answers each and about the same excess, the
 * baseline only needs {@value #STEADY_RATIO}x, unless lost packets ({@link #lostPackets}) or the line's jitter
 * ({@link #jitterHolds}) alone give such a row.
 *
 * <p><b>Frames.</b> A client answers at the start of a frame, before the frame's ticks, so an answer can wait for a whole
 * frame, on top of the line's jitter ({@link #lineJitter}): that is no hold. What proves one is a tick that came after the
 * answer was due by more than that jitter, from a frame that ran without answering. Without it the hold only counts for a
 * client whose frames are shorter than a tick ({@link AnswerFrames}, and no stutter within a second), and only by as much
 * as it is longer than any tick gap beyond that jitter. See {@code docs/checks/backtrack-fakelag.md}.
 */
final class InboundHolds {

    static final int INBOUND_EXCESS_MS = 50;
    static final double BACKTRACK_RATIO = 3.0D;
    static final int STEADY_HOLDS = 6;
    static final int STEADY_MIN_ANSWERS = 3;
    static final long STEADY_SPREAD_MS = 15L;
    static final double STEADY_RATIO = 1.5D;
    static final double STEADY_PRIOR_SECONDS = 10.0D;
    static final long RESEND_SLACK_MS = 3L;
    /** A hold let go at once: its answers arrive within this (a frame, and what the line splits). */
    static final long AT_ONCE_MS = 25L;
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

    private final SubCheck check;
    private final LagLine line;
    private final FightHolds rate;
    private final HeldShare share;
    private final HeldHits heldHits;

    // Hold in progress.
    private boolean holding;
    private long start;
    private long maxExcess;
    private int answers;
    /** Arrival of this hold's first answer, and how long after it the last one came. */
    private long first;
    private long span;
    /** How long after one of the held answers was due a frame still began before it, at most. */
    private long overdue;
    private long lineJitter;
    /** The last flying packet that came as close behind another as the ticks of one frame do. */
    private long lastCatchUp = -1;
    private final AnswerFrames frames = new AnswerFrames();
    // The last combat holds.
    private final long[] steadyExcess = new long[STEADY_HOLDS];
    private final int[] steadyAnswers = new int[STEADY_HOLDS];
    private final long[] steadySpan = new long[STEADY_HOLDS];
    private int combatHolds;
    private long failed;
    private final LevelHolds levels = new LevelHolds();

    InboundHolds(SubCheck check, LagLine line, FightHolds rate, HeldShare share, HeldHits heldHits) {
        this.check = check;
        this.line = line;
        this.rate = rate;
        this.share = share;
        this.heldHits = heldHits;
    }

    /** Call for every answer, also those that are not judged. */
    void onFrame(long nanos) {
        frames.onAnswer(nanos);
    }

    void onTick(long nanos) {
        frames.onTick(nanos);
        if (line.lastFlying >= 0 && nanos - line.lastFlying <= SAME_FRAME_MS * MS) {
            lastCatchUp = nanos;
        }
    }

    /** The floor is not known or too high to judge a hold. */
    void abort() {
        holding = false;
    }

    void onAnswer(PlayerContext player, long nanos, long rttNanos, long floor) {
        long failures = failed;
        judge(player, nanos, rttNanos, floor);
        if (failures == failed) {
            onLevel(player, nanos, rttNanos, floor);
        } else {
            levels.ended(rttNanos - floor);
        }
    }

    /** {@link LevelHolds}, at any floor. */
    void onLevel(PlayerContext player, long nanos, long rttNanos, long floor) {
        long excess = rttNanos - floor;
        if (excess > INBOUND_EXCESS_MS * MS + Math.round(check.settings().margin * MS)) {
            levels.held(nanos, excess, levels.holding() || rate.inCombat(nanos - rttNanos));
        } else if (levels.ended(excess)) {
            check.failWeighted(player, FightHolds.weight(levels.middle()), levels.middle() / 1e6, String.format(
                    "answers %.0fms above the %.0fms floor from the first to the last of a hold, %d combat holds in a row"
                            + " like that", levels.middle() / 1e6, floor / 1e6, levels.row()) + heldHits.note());
        }
    }

    private void judge(PlayerContext player, long nanos, long rttNanos, long floor) {
        long excess = rttNanos - floor;
        if (excess > INBOUND_EXCESS_MS * MS + Math.round(check.settings().margin * MS)) {
            held(player, nanos, rttNanos, floor);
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
            share.onHold(player, start, maxExcess, floor);
            ended(player, nanos, floor, heldBeyondFrame(nanos, gap, skips));
        }
    }

    private void held(PlayerContext player, long nanos, long rttNanos, long floor) {
        if (!holding) {
            holding = true;
            start = nanos - rttNanos;
            maxExcess = 0;
            answers = 0;
            first = nanos;
            overdue = Long.MIN_VALUE;
            long calm = player.calmAllowanceNanos(nanos, floor);
            lineJitter = calm < 0 ? LINE_MAX_MS * MS : Math.max(LINE_MIN_MS * MS, Math.min(LINE_MAX_MS * MS, calm));
        }
        long excess = rttNanos - floor;
        maxExcess = Math.max(maxExcess, excess);
        answers++;
        span = nanos - first;
        if (line.lastFlying >= 0) {
            overdue = Math.max(overdue, excess - (nanos - frameStart(nanos, player.skipsTicks())));
        }
    }

    /**
     * A hold has ended. {@code proven}: false if the client's own frames explain it. Such a hold never fails, but it is
     * still what this player's line and game do, so it counts for the calm rate and breaks a row of equal holds.
     */
    private void ended(PlayerContext player, long nanos, long floor, boolean proven) {
        if (!rate.inCombat(start)) {
            rate.addCalm();
            return;
        }
        int slot = combatHolds++ % STEADY_HOLDS;
        steadyExcess[slot] = maxExcess;
        steadyAnswers[slot] = answers;
        steadySpan[slot] = span;
        boolean steady = steady() && !jitterHolds() && !lostPackets(floor);
        check.judged++;
        if (!proven) {
            return;
        }
        int recent = rate.addCombat(nanos);
        if (rate.tooOften(recent, steady)) {
            failed++;
            // Every failed hold is reported; only confirmed ones count as violations for punishment.
            check.failWeighted(player, FightHolds.weight(maxExcess), maxExcess / 1e6, String.format(
                    "answers held %.0fms above the %.0fms floor with smooth ticks, %d combat holds in %ds%s",
                    maxExcess / 1e6, floor / 1e6, recent, FightHolds.WINDOW_SECONDS,
                    steady ? ", all of the same length" : "") + heldHits.note());
        }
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

    /** True if the last {@link #STEADY_HOLDS} combat holds were long and all of about the same excess. */
    private boolean steady() {
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (int k = 0; k < STEADY_HOLDS; k++) {
            if (steadyAnswers[k] < STEADY_MIN_ANSWERS) {
                return false;
            }
            min = Math.min(min, steadyExcess[k]);
            max = Math.max(max, steadyExcess[k]);
        }
        return max - min <= STEADY_SPREAD_MS * MS;
    }

    /** True if the usual answer comes nearer to a hold than to the floor: the longest of many then hold by themselves. */
    private boolean jitterHolds() {
        return 2.0D * line.meanExcess > INBOUND_EXCESS_MS * MS;
    }

    /**
     * True if one lost packet per hold explains a row of steady ones. TCP sends it again a round trip after a later one
     * was written, at once or a tick later, so every loss holds for about the same time and then lets everything go at
     * once. The resend took the line's round trip (at least the floor, usually {@link LagLine#usualExcess} more), and its
     * answer came as late as this player's usually do.
     */
    private boolean lostPackets(long floor) {
        long sum = 0;
        int atOnce = 0;
        for (int k = 0; k < STEADY_HOLDS; k++) {
            sum += steadyExcess[k];
            atOnce += steadySpan[k] <= AT_ONCE_MS * MS ? 1 : 0;
        }
        long mean = sum / STEADY_HOLDS;
        return 2 * atOnce > STEADY_HOLDS && mean >= floor
                && mean <= floor + Math.round(2.0D * line.usualExcess) + TICK_NANOS + RESEND_SLACK_MS * MS;
    }
}
