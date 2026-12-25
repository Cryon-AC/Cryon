package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * BacktrackG's verdict: the last fights together, and how much of their rise the line and the client's own frames
 * explain. O(blocks) when a fight ends, no allocation.
 */
final class StepFights {

    static final int STEP_MS = 9;
    static final int FIGHTS = 3;
    static final int BIG_STEP_MS = 60;
    static final int BIG_FIGHTS = 2;
    static final int WINDOW_SECONDS = 300;
    /** Standard errors of the calm blocks' level and the fights' together. */
    static final int SIGMAS = 5;
    /** Standard errors on top of the step itself: a lift just beyond it is no noise. */
    static final int STEP_SIGMAS = 1;
    /** Blocks the fights of the window must have together, and one fight for the big step. */
    static final int MIN_BLOCKS = 6;
    static final int MIN_BIG_BLOCKS = 2;
    /** The fights' own spread counts from this many blocks beyond the first of each. */
    static final int MIN_FREE_BLOCKS = 3;
    /** ... and up to this many times the calm blocks' variance: a hold that lets go within a fight spreads them more. */
    static final int WIDER = 4;
    /** A line that moved over a fight was not in the middle all through it: what is left of the move, squared. */
    static final double MOVED_LEFT = 0.2D;
    /** The fewest runs of ticks, calm and in the fights, that say something. */
    static final int MIN_RUNS = 4;
    /** One run's or block's spread strays from the next by half of it: 1.6 standard errors of their median, times √n. */
    private static final double SPREAD_NOISE = 1D;
    /** Nobody fights at under 10 fps. */
    private static final int LONGEST_FRAME_MS = 100;
    /** The answers' own spread counts beside the ticks' only where both grew to more than this many times the calm one. */
    private static final int BOTH_GREW = 2;
    private static final int TICK_MS = 50;
    /** The fight in progress and the last eight. */
    private static final int RING = 9;

    private final CalmLine calm;
    private final KeepAliveLine keepAlives;
    private final StepFight[] fights = new StepFight[RING];
    /** The one in progress, or the next. */
    private int current;
    /** The last judged fight still waits for the calm play after it ({@link CalmLine#moved}). */
    private boolean unsettled;
    /** The first {@link #count}: the fights being measured, one or those of the window. */
    private final StepFight[] measured = new StepFight[RING];
    private int count;
    private final float[] scratch = new float[RING * StepFight.BLOCKS];
    /** Fights that stood over the step, and the last one's lift (ms). */
    int stepped;
    float lastStep = Float.NaN;

    StepFights(CalmLine calm, KeepAliveLine keepAlives) {
        this.calm = calm;
        this.keepAlives = keepAlives;
        for (int i = 0; i < RING; i++) {
            fights[i] = new StepFight();
        }
    }

    StepFight current() {
        return fights[current];
    }

    /** The next fight starts: the calm play sent after {@code since} tells whether the line itself had moved. */
    void settle(long since) {
        if (!unsettled) {
            return;
        }
        unsettled = false;
        StepFight f = fights[(current + RING - 1) % RING];
        float moved = calm.moved(f, since);
        if (!Float.isNaN(moved)) {
            f.calmMoved(moved);
        }
    }

    /** The fight in progress, whose calm level is known, ended with at least one block. */
    void end(PlayerContext player, SubCheck check, long nanos) {
        CheckSettings s = check.settings();
        StepFight f = fights[current];
        measured[0] = f;
        count = 1;
        f.step = middleLift();
        f.end = nanos;
        unsettled = true;
        double bigLimit = Math.max(BIG_STEP_MS + s.margin, SIGMAS * standardError(f.calmVariance, f.size(), 1));
        f.held = keepAlives.lift();
        f.big = f.size() >= MIN_BIG_BLOCKS && f.step >= bigLimit && f.step >= bigLimit + frameWait(f, f.step);
        if (f.framesLastTicks()) {
            f.lower(Float.isNaN(f.held) ? TICK_MS : Math.max(0F, f.step - f.held));
        }
        current = (current + 1) % RING;
        fights[current].end = Long.MIN_VALUE;
        lastStep = f.step;
        check.judged++;
        double limit = STEP_MS + s.margin;
        if (f.step < limit) {
            check.pass();
            return;
        }
        stepped++;
        measureWindow(nanos);
        int recentStepped = 0;
        int recentBig = 0;
        int blocks = 0;
        float min = Float.MAX_VALUE;
        float max = 0;
        for (int i = 0; i < count; i++) {
            StepFight g = measured[i];
            recentBig += g.big ? 1 : 0;
            blocks += g.size();
            if (g.step >= limit) {
                recentStepped++;
                min = Math.min(min, g.step);
                max = Math.max(max, g.step);
            }
        }
        boolean several = recentStepped >= FIGHTS && 2 * recentStepped >= count && blocks >= MIN_BLOCKS;
        double lift = several ? middleLift() : 0;
        double lineLimit = several ? lineLimit(limit, blocks) + frameWait(f, lift) : 0;
        // Several separate fights already: the failure is confirmed at once.
        if (several && lift >= lineLimit) {
            check.failWeighted(player, s.threshold, lift, String.format(
                    "answers while fighting %.0fms above the calm %.0fms in %d of the last %d fights (%.0f-%.0fms, limit"
                            + " %.0fms)", lift, f.calmLevel, recentStepped, count, min, max, lineLimit));
        } else if (f.big && recentBig >= BIG_FIGHTS) {
            check.failWeighted(player, s.threshold, f.step, String.format(
                    "answers while fighting %.0fms above the calm %.0fms, %d fights in %ds over %.0fms", f.step,
                    f.calmLevel, recentBig, WINDOW_SECONDS, bigLimit));
        }
    }

    private void measureWindow(long nanos) {
        count = 0;
        for (StepFight f : fights) {
            if (f.end != Long.MIN_VALUE && nanos - f.end <= WINDOW_SECONDS * LagLine.SECOND) {
                measured[count++] = f;
            }
        }
    }

    /** The middle of all measured blocks. */
    private float middleLift() {
        int n = 0;
        for (int i = 0; i < count; i++) {
            n = StepFight.copy(measured[i].lift, measured[i].size(), scratch, n);
        }
        return CalmLine.median(scratch, n);
    }

    /** Standard error of the median of {@code blocks} blocks above the calm level of {@code fights} fights. */
    private static double standardError(double calmVariance, int blocks, int fights) {
        // Fights that follow each other share most of their calm blocks.
        return Math.sqrt(Math.PI / 2 * calmVariance * (1D / blocks + 1D / CalmLine.BLOCKS / Math.max(1, fights / 2D)));
    }

    /** The least {@link #middleLift} of the measured fights that the line does not explain. */
    private double lineLimit(double stepLimit, int blocks) {
        int settled = 0;
        double calmVariance = 0;
        double strayed = 0;
        double moved = 0;
        for (int i = 0; i < count; i++) {
            StepFight f = measured[i];
            calmVariance += f.calmVariance;
            strayed += f.strayed();
            if (!Float.isNaN(f.moved)) {
                settled++;
                moved += f.moved * f.moved;
            }
        }
        // Frames about as long as a tick wait alike for seconds: the calm blocks may stray less than the fights' own.
        double variance = calmVariance / count;
        if (blocks - count >= MIN_FREE_BLOCKS) {
            variance = Math.max(variance, Math.min(strayed / (blocks - count), WIDER * variance));
        }
        double error = standardError(variance, blocks, count);
        if (settled > 0) {
            // Blocks of one fight move together: the error falls with the fights, not with their blocks.
            error = Math.sqrt(error * error + MOVED_LEFT * moved / settled / count);
        }
        return Math.max(stepLimit + STEP_SIGMAS * error, SIGMAS * error);
    }

    /**
     * How much of the measured fights' {@code lift} may be the client's frames, the last of the fights {@code ended}: no
     * more than the answers rose above the keep-alives, which wait for no frame.
     */
    private double frameWait(StepFight ended, double lift) {
        double wait = frameWait(ended);
        int known = 0;
        for (int i = 0; i < count; i++) {
            if (!Float.isNaN(measured[i].held)) {
                scratch[known++] = measured[i].held;
            }
        }
        return 2 * known <= count ? wait : Math.max(0, Math.min(wait, lift - CalmLine.median(scratch, known)));
    }

    /**
     * How long an answer's wait for the client's next frame may have grown from calm to the measured fights, the last of
     * them {@code ended}: nothing where own packets were flushed every few ticks, which is no slow frame. The ticks tell;
     * for a client too still to send as many runs of them as it filled blocks, the answers do as well.
     */
    private double frameWait(StepFight ended) {
        if (ended.flushed() && !calm.flushed()) {
            return 0;
        }
        int runs = 0;
        int calmRuns = 0;
        double calmRunSum = 0;
        for (int i = 0; i < count; i++) {
            StepFight f = measured[i];
            runs = StepFight.copy(f.run, f.runSize(), scratch, runs);
            calmRuns += f.calmRuns;
            calmRunSum += f.calmRuns * (double) f.calmRun;
        }
        boolean ticks = runs >= MIN_RUNS && calmRuns >= MIN_RUNS;
        double tickSpread = ticks ? CalmLine.median(scratch, runs) : 0;
        double wait = ticks ? wait(tickSpread, calmRunSum / calmRuns, runs) : 0;
        int blocks = 0;
        double calmSum = 0;
        for (int i = 0; i < count; i++) {
            StepFight f = measured[i];
            blocks = StepFight.copy(f.spread, f.size(), scratch, blocks);
            calmSum += f.size() * (double) f.calmSpread;
        }
        boolean still = !ticks || runs < 2 * blocks / 3;
        if (still) {
            return Math.max(wait, wait(CalmLine.upperQuartile(scratch, blocks), calmSum / blocks, blocks));
        }
        return tickSpread > BOTH_GREW * calmRunSum / calmRuns
                ? Math.max(wait, wait(CalmLine.median(scratch, blocks), BOTH_GREW * calmSum / blocks, blocks)) : wait;
    }

    /** Half a frame of F ms: an arrival that waits for one spreads by a variance of F²/12 more. */
    private static double wait(double spread, double calmSpread, int n) {
        double grown = spread - (1 + SPREAD_NOISE / Math.sqrt(n)) * calmSpread;
        return grown <= 0 ? 0 : Math.min(LONGEST_FRAME_MS, Math.sqrt(12 * grown)) / 2;
    }
}
