package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SMOOTH_GAP_MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;

/**
 * BacktrackA: the server's packets held back while fighting, on a client that ticks smoothly. A hold is a run of late
 * answers; {@link HoldRate} says if there are too many in combat.
 */
final class InboundHolds {

    static final int INBOUND_EXCESS_MS = 50;
    static final double BACKTRACK_RATIO = 3.0D;
    /**
     * A cheat holds for its configured delay every time, a bad connection for whatever the loss costs. When the last
     * {@value #STEADY_HOLDS} combat holds of BacktrackA all lasted {@value #STEADY_MIN_ANSWERS}+ answers and their
     * excess differs by at most {@value #STEADY_SPREAD_MS} ms, the baseline only needs {@value #STEADY_RATIO}x, and its
     * prior counts as {@value #STEADY_PRIOR_SECONDS} s: a line that pauses for the same time again and again (a Wi-Fi
     * scan) holds in and out of combat alike.
     *
     * <p>Unless a lost packet costs just that. TCP sends it again a round trip after a later one was written: at once
     * if the same tick wrote more, a tick later if it did not (or if a proxy sends each tick as one packet). So every
     * loss on a line holds for about the same time, a round trip and up to a tick, and then lets everything go at once.
     * A row of that length ({@value #RESEND_SLACK_MS} ms over it at most) says nothing by being equal, unless half of
     * its holds let go bit by bit, and is judged like uneven holds.
     *
     * <p>Or unless the line's jitter alone makes holds: the longest of many round trips all lie near the top of its
     * spread. That is a line where the usual answer comes nearer to a hold than to the floor ({@link #jitterHolds}).
     */
    static final int STEADY_HOLDS = 6;
    static final int STEADY_MIN_ANSWERS = 3;
    static final long STEADY_SPREAD_MS = 15L;
    static final double STEADY_RATIO = 1.5D;
    static final double STEADY_PRIOR_SECONDS = 10.0D;
    static final long RESEND_SLACK_MS = 3L;
    /** A row of holds let go at once: the answers of each arrive within this (a frame, and what the line splits). */
    static final long AT_ONCE_MS = 25L;
    /**
     * BacktrackA and frames (#131). A client answers at the start of a frame, before the frame's ticks, so an answer
     * can wait for a whole frame: up to a tick or more at 20 fps or less, on top of the line's jitter. That wait is no
     * hold. What proves one is a tick: a flying packet that arrives after the answer was due (sent + floor) by more
     * than the line's jitter comes from a frame that ran without answering. Without such a tick the hold only counts
     * for a client whose answers show frames shorter than a tick ({@link AnswerFrames}) and whose ticks show no long
     * frame between them for {@link #SHORT_FRAMES_NANOS} (a stutter), and only by as much as it is longer than any tick
     * gap beyond that jitter. The jitter is the player's own calm answers' ({@link PlayerContext#calmAllowanceNanos}),
     * at least {@value #LINE_MIN_MS} ms (what {@link #INBOUND_EXCESS_MS} leaves beyond a frame of half a tick) and at
     * most {@value #LINE_MAX_MS} ms, which is also what it is while the calm answers are not known.
     *
     * <p>A flying packet leaves only when its tick has done the work before it, so on a slow PC it does not date its
     * frame. Two ticks of one frame come up to {@value #SAME_FRAME_MS} ms apart (and half of what the jitter is above
     * its minimum more), with no answer between them, and the frame began at the first. That first one follows the
     * frame's answers by up to {@value #FIRST_TICK_MS} ms: for a client that ran two ticks in a frame lately
     * ({@link #CATCH_UP_NANOS}), only a longer wait between an answer and its flying packet shows a frame without a
     * tick.
     */
    static final long LINE_MIN_MS = 25L;
    static final long LINE_MAX_MS = 50L;
    static final long FIRST_TICK_MS = 20L;
    static final long SAME_FRAME_MS = 30L;
    private static final long CATCH_UP_NANOS = 5_000_000_000L;
    private static final long LONGEST_FRAME_NANOS = 100_000_000L;
    private static final long SHORT_FRAMES_NANOS = 1_000_000_000L;

    private final LagRule rule;
    private final LagLine line;
    private final HoldRate rate;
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
    /** The line's jitter in this hold (see {@link #LINE_MIN_MS}). */
    private long lineJitter;
    /** The last flying packet that came as close behind another as the ticks of one frame do. */
    private long lastCatchUp = -1;
    private final AnswerFrames frames = new AnswerFrames();
    // The last combat holds: excess, answer count and span, newest at steadyNext - 1.
    private final long[] steadyExcess = new long[STEADY_HOLDS];
    private final int[] steadyAnswers = new int[STEADY_HOLDS];
    private final long[] steadySpan = new long[STEADY_HOLDS];
    private int steadyNext;
    private int steadyCount;

    InboundHolds(LagRule rule, LagLine line, HoldRate rate, HeldShare share, HeldHits heldHits) {
        this.rule = rule;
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
        CheckSettings s = rule.settings();
        long excess = rttNanos - floor;
        if (excess > INBOUND_EXCESS_MS * MS + Math.round(s.margin * MS)) {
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
            ended(player, s, nanos, floor, heldBeyondFrame(nanos, gap, skips));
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
    private void ended(PlayerContext player, CheckSettings s, long nanos, long floor, boolean proven) {
        if (!rate.inCombat(start)) {
            rate.addCalm();
            return;
        }
        steadyExcess[steadyNext] = maxExcess;
        steadyAnswers[steadyNext] = answers;
        steadySpan[steadyNext] = span;
        steadyNext = (steadyNext + 1) % STEADY_HOLDS;
        steadyCount = Math.min(STEADY_HOLDS, steadyCount + 1);
        boolean steady = steady() && !jitterHolds() && !lostPackets(line.floor(nanos));
        rule.seen++;
        if (!proven) {
            return;
        }
        int recent = rate.addCombat(nanos);
        if (!s.enabled || !rate.tooOften(recent, steady)) {
            return;
        }
        // Every failed hold is reported; only confirmed ones count as violations for punishment.
        rule.fail(player, s, HoldRate.weight(maxExcess), maxExcess / 1e6, String.format(
                "answers held %.0fms above the %.0fms floor with smooth ticks, %d combat holds in %ds%s",
                maxExcess / 1e6, floor / 1e6, recent, HoldRate.EPISODE_WINDOW_SECONDS,
                steady ? ", all of the same length" : "") + heldHits.note());
    }

    /** BacktrackA: true if no frame of this client explains the hold that just ended (see {@link #LINE_MIN_MS}). */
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
        long lately = line.maxGapSince(nanos - SHORT_FRAMES_NANOS, nanos, skips);
        return lately >= 0 && lately <= TICK_NANOS + lineJitter;
    }

    /**
     * Arrival of the first flying packet of the last frame that ran a tick (see {@link #LINE_MIN_MS}). For a client
     * that skips idle ticks ({@code skips}) a later answer shows a frame as well, once the line cannot have split it
     * from the answer at {@code nanos}.
     */
    private long frameStart(long nanos, boolean skips) {
        long together = SAME_FRAME_MS * MS + (lineJitter - LINE_MIN_MS * MS) / 2;
        long start = line.lastFlying;
        int n = line.flyings();
        for (int k = 1; k < n && !line.answeredBefore(k); k++) {
            long before = line.flying(k + 1);
            if (start - before > together || line.lastFlying - before > LONGEST_FRAME_NANOS) {
                break;
            }
            start = before;
        }
        n = skips ? line.answers() : 0;
        for (int k = 1; k <= n; k++) {
            long answer = line.answer(k);
            if (answer - start <= 0) {
                break;
            }
            if (nanos - answer > LINE_MAX_MS * MS) {
                return answer;
            }
        }
        return start;
    }

    /** True if the last {@link #STEADY_HOLDS} combat inbound holds were long and all of about the same excess. */
    private boolean steady() {
        if (steadyCount < STEADY_HOLDS) {
            return false;
        }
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

    /** True if this line's jitter alone holds answers for as long as a cheat (see {@link #STEADY_HOLDS}). */
    private boolean jitterHolds() {
        return 2.0D * line.meanExcess > INBOUND_EXCESS_MS * MS;
    }

    /** True if one lost packet per hold explains a row of steady holds (see {@link #STEADY_HOLDS}). */
    private boolean lostPackets(long floor) {
        long sum = 0;
        int atOnce = 0;
        for (int k = 0; k < STEADY_HOLDS; k++) {
            sum += steadyExcess[k];
            atOnce += steadySpan[k] <= AT_ONCE_MS * MS ? 1 : 0;
        }
        long mean = sum / STEADY_HOLDS;
        // The resend took the line's round trip (at least the floor, usually line.usualExcess more) and up to a tick
        // before it, and its answer came as late as this player's answers usually do.
        return 2 * atOnce > STEADY_HOLDS && mean >= floor
                && mean <= floor + Math.round(2.0D * line.usualExcess) + TICK_NANOS + RESEND_SLACK_MS * MS;
    }
}
