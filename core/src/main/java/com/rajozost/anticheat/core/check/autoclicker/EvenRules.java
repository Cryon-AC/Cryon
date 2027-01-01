package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * The last 100 intervals are too even for a hand: AutoClickerD (1-tick gaps), AutoClickerE (two adjacent lengths) and
 * AutoClickerG (variance). Judged every 10 intervals, O(1) but for G with intervals of unknown length; no allocation.
 *
 * <p>Those are in the window at their shortest. Together they are at most {@link TickAnchors#skippedSinceFloor} ticks
 * longer, which D and G give the player; E, whose margin is 0, leaves out a window that holds one.
 */
final class EvenRules {

    static final int INTERVALS = 100;
    /** AutoClickerD: judgements in a row before a failure over a break (190 intervals). */
    private static final int ONE_TICK_LONG_RUN = 10;
    /**
     * AutoClickerD: how much lower its margin is over a click a tick (20 clicks/s). Two fingers in turns, who need the
     * room, do not click that fast; a program there has its other gaps at 0 ticks.
     */
    private static final double FASTER_THAN_TICKS = 0.03D;
    /** AutoClickerE: lowest mean rate (clicks per second) of a judged window. */
    private static final double TIGHT_MIN_CPS = 12.0D;
    /**
     * AutoClickerE: judgements in a row before a failure for clicks that are a program's by their spread too ({@link
     * GapSpread}; 140 intervals, legit traces at most 4), for any others (340 intervals), and over a break (490 intervals).
     */
    static final int TIGHT_RUN = 5;
    private static final int TIGHT_BEAT_RUN = 25;
    private static final int TIGHT_LONG_RUN = 40;
    /** AutoClickerG: rate band (clicks per second) of a judged window; above it a hand is as steady at tick level. */
    private static final double STEADY_MIN_CPS = 5.0D;
    private static final double STEADY_MAX_CPS = 10.5D;
    /** AutoClickerG: judgements in a row before a failure (170 intervals), and over a break (330 intervals). */
    static final int STEADY_RUN = 8;
    private static final int STEADY_LONG_RUN = 24;
    /**
     * AutoClickerG: a fixed delay keeps its tempo. The longest and the shortest of the windows of so many judgements
     * (250 intervals) differ by at most this share; a hand tires and recovers.
     */
    private static final int TEMPO_JUDGEMENTS = 16;
    private static final double TEMPO_CHANGE = 0.02D;

    private final SubCheck oneTickRule;
    private final SubCheck tightRule;
    private final SubCheck steadyRule;
    private final TickAnchors anchors;
    private final GapSpread spread;
    final IntervalWindow window = new IntervalWindow(INTERVALS);
    // Of each interval in the window: whether its length is unknown, its floor, and whether its click was mixed.
    private final boolean[] unknown = new boolean[INTERVALS];
    private final int[] floors = new int[INTERVALS];
    private final boolean[] mixed = new boolean[INTERVALS];
    private int mixedCount;
    private int unknownCount;
    private int unknownSum;
    private int unknownSquares;
    /** Of the unknown ones, those that may be 1 tick. */
    private int unknownOnes;
    /** Intervals since the last pause of {@link IntervalWindow#PAUSE_TICKS}. */
    private long sincePause;
    /**
     * AutoClickerE: false after a pause that ended a window faster than 20 clicks/s (band 0-1, drag or butterfly); then
     * only the intervals after the pause are judged, as before issue #37.
     */
    private boolean tightAcrossPause = true;
    final JudgedRun oneTick;
    final JudgedRun tight;
    final JudgedRun steady;
    /** AutoClickerG: how many ticks the windows of the last judgements took. */
    private final int[] tempo = new int[TEMPO_JUDGEMENTS];
    private long tempoCount;
    /** AutoClickerD: most 1-tick intervals in a judged window. */
    int mostOnes;

    EvenRules(SubCheck oneTickRule, SubCheck tightRule, SubCheck steadyRule, TickAnchors anchors,
              GapSpread spread) {
        this.oneTickRule = oneTickRule;
        this.tightRule = tightRule;
        this.steadyRule = steadyRule;
        this.anchors = anchors;
        this.spread = spread;
        oneTick = new JudgedRun(oneTickRule, ONE_TICK_LONG_RUN);
        tight = new JudgedRun(tightRule, TIGHT_LONG_RUN);
        steady = new JudgedRun(steadyRule, STEADY_LONG_RUN);
    }

    void onBreak() {
        window.onBreak();
        oneTick.onBreak();
        tight.onBreak();
        steady.onBreak();
    }

    void onPause() {
        sincePause = 0L;
        tightAcrossPause = window.sum >= Math.min(window.count, INTERVALS);
        if (!tightAcrossPause) {
            tight.restart();
        }
    }

    void add(PlayerContext player, ClickInterval i) {
        int slot = window.slot();
        if (unknown[slot]) {
            countUnknown(window.at(slot), -1);
        }
        mixedCount += (i.mixed ? 1 : 0) - (mixed[slot] ? 1 : 0);
        mixed[slot] = i.mixed;
        floors[slot] = i.floor;
        unknown[slot] = !i.known();
        if (unknown[slot]) {
            countUnknown(i.ticks, 1);
        }
        window.add(i.ticks);
        sincePause++;
        if (window.due()) {
            judgeSteady(player);
        }
        // An interval of unknown length may be an outlier.
        if (window.full() && sincePause % IntervalWindow.STEP == 0L && (tightAcrossPause || sincePause >= INTERVALS)
                && unknownCount == 0) {
            judgeTight(player);
        }
        // A clicker turned off before a pause does not fail the next human clicks.
        if (window.due() && sincePause >= IntervalWindow.STEP) {
            judgeOneTick(player);
        }
    }

    private void countUnknown(int ticks, int sign) {
        unknownCount += sign;
        unknownSum += sign * ticks;
        unknownSquares += sign * ticks * ticks;
        unknownOnes += ticks == 1 ? sign : 0;
    }

    /** The most ticks the window's intervals of unknown length may lack together. */
    private int missingTicks() {
        return anchors.skippedSinceFloor(floors[window.slot()]);
    }

    /** AutoClickerD: more than {@code margin} of the window's intervals are exactly one tick. */
    private void judgeOneTick(PlayerContext player) {
        // Those of unknown length count as one tick but for as many as the window's skipped ticks allow to be longer.
        int missing = unknownOnes > 0 ? missingTicks() : 0;
        int ones = window.histogram[1] - Math.min(missing, unknownOnes);
        mostOnes = Math.max(mostOnes, ones);
        // The newest intervals must be as even on their own: older ones only confirm it, so clicking that turned human
        // stops failing at once instead of after the whole window has passed.
        int recent = 0;
        int recentUnknown = 0;
        for (int k = 1; k <= IntervalWindow.STEP; k++) {
            if (window.newest(k) == 1) {
                recent++;
                recentUnknown += unknown[(int) ((window.count - k) % INTERVALS)] ? 1 : 0;
            }
        }
        recent -= Math.min(missing, recentUnknown);
        CheckSettings s = oneTickRule.settings();
        double share = (double) ones / INTERVALS;
        double margin = s.margin - (window.sum + missing < INTERVALS ? FASTER_THAN_TICKS : 0.0D);
        oneTick.add(share > margin && recent > margin * IntervalWindow.STEP, window.oneFight());
        if (oneTick.fails(1.0D)) {
            // Full weight at a click in every tick (share 1).
            double weight = 1.0D + Math.min(1.0D, (share - margin) / Math.max(1e-9, 1.0D - margin));
            oneTickRule.failWeighted(player, weight, share - margin, String.format(
                    "%d of the last %d click intervals exactly 1 tick", ones, INTERVALS));
        }
    }

    /**
     * AutoClickerE: the mean rate is at least {@link #TIGHT_MIN_CPS} and at most {@code margin} of the 100 intervals lie
     * outside {@code floor(mean)} and {@code floor(mean) + 1} ticks. Two fingers in even turns are as tight for a while.
     */
    private void judgeTight(PlayerContext player) {
        // Mean interval in ticks is sum / 100; a rate of c clicks per second is a mean of 20 / c ticks.
        int low = window.sum / INTERVALS;
        int outliers = INTERVALS - window.histogram[low] - window.histogram[low + 1];
        CheckSettings s = tightRule.settings();
        tight.add(window.sum * TIGHT_MIN_CPS <= 20.0D * INTERVALS && outliers <= s.margin, window.oneFight());
        if (!tight.fails(TIGHT_RUN)) {
            return;
        }
        int n = judged(tight);
        if (tight.length < TIGHT_BEAT_RUN && low > 0 && !spread.drawn(n) && !spread.scheduled(n)) {
            tightRule.pass();
        } else {
            tightRule.failWeighted(player, 1.0D, tight.length - TIGHT_RUN + 1, String.format(
                    "%d click intervals in a row only %d or %d ticks (%.1f clicks/s)", n, low, low + 1,
                    window.sum == 0 ? 20.0D : 20.0D * INTERVALS / window.sum));
        }
    }

    /** The intervals a run of judgements covers. */
    private static int judged(JudgedRun run) {
        return INTERVALS + (run.length - 1) * IntervalWindow.STEP;
    }

    /**
     * AutoClickerG: at {@link #STEADY_MIN_CPS}-{@link #STEADY_MAX_CPS} clicks/s the variance of the 100 intervals minus
     * {@code f(1 - f)}, the least any whole-tick intervals with that mean have, in a tempo that stays ({@link
     * #keepsTempo}).
     */
    private void judgeSteady(PlayerContext player) {
        int missing = unknownCount > 0 ? missingTicks() : 0;
        int sum = window.sum;
        // Mean m = sum / 100 ticks; the band is 20 / m clicks per second.
        boolean inBand = sum * STEADY_MAX_CPS >= 20.0D * INTERVALS
                && (sum + missing) * STEADY_MIN_CPS <= 20.0D * INTERVALS;
        boolean outOfBand = (sum + missing) * STEADY_MAX_CPS < 20.0D * INTERVALS
                || sum * STEADY_MIN_CPS > 20.0D * INTERVALS;
        double mean = (double) sum / INTERVALS;
        double most = (double) (sum + missing) / INTERVALS;
        double excess = inBand ? steadyExcess(mean, most, missing) : Double.NaN;
        CheckSettings s = steadyRule.settings();
        boolean regular = excess <= s.margin;
        if (!regular && missing > 0 && !outOfBand && !(unsteadyAtLeast(mean, most) > s.margin)) {
            // Neither steady nor unsteady whatever the intervals of unknown length were: the run waits.
            return;
        }
        tempo[(int) (tempoCount++ % TEMPO_JUDGEMENTS)] = sum;
        steady.add(regular, window.oneFight());
        if (steady.fails(STEADY_RUN) && keepsTempo()) {
            steadyRule.failWeighted(player, 1.0D, s.margin - excess, String.format(
                    "%d click intervals in a row with variance %.2f over the whole-tick minimum (%.1f clicks/s)",
                    judged(steady), excess, 20.0D * INTERVALS / sum));
        }
    }

    private boolean keepsTempo() {
        int least = Integer.MAX_VALUE;
        int most = 0;
        for (int k = 0; k < Math.min(tempoCount, TEMPO_JUDGEMENTS); k++) {
            least = Math.min(least, tempo[k]);
            most = Math.max(most, tempo[k]);
        }
        return most - least <= TEMPO_CHANGE * least;
    }

    /**
     * The most the window's variance can be over the whole-tick minimum. For d missing ticks the variance is at most that
     * with all of them on the longest interval of unknown length (sum of x * d at most longest * d, of d * d at most d
     * squared): convex in d, so largest at none or all of them. Less the whole-tick minimum at its least over the means
     * between.
     */
    private double steadyExcess(double mean, double most, int missing) {
        int longest = 0;
        for (int k = 0; missing > 0 && k < INTERVALS; k++) {
            longest = unknown[k] ? Math.max(longest, window.at(k)) : longest;
        }
        double least = Math.floor(mean) != Math.floor(most) ? 0.0D
                : Math.min(wholeTickVariance(mean), wholeTickVariance(most));
        double all = (window.squares + 2.0D * longest * missing + (double) missing * missing) / INTERVALS - most * most;
        // Without one mixed click the two gaps around it are one: twice their product more in the sum of squares, less
        // what the longer mean takes off, about the mean's square in all.
        return Math.max((double) window.squares / INTERVALS - mean * mean, all) - least
                + mixedCount * mean * mean / INTERVALS;
    }

    /**
     * The least variance over the whole-tick minimum the window can have with its intervals of unknown length anywhere,
     * for a mean between {@code mean} and {@code most}: the known intervals' spread around their own mean (all intervals
     * around any mean spread at least that much), less the largest whole-tick minimum.
     */
    private double unsteadyAtLeast(double mean, double most) {
        int known = INTERVALS - unknownCount;
        if (known == 0) {
            return Double.NEGATIVE_INFINITY;
        }
        double sum = window.sum - unknownSum;
        double spread = (window.squares - unknownSquares) - sum * sum / known;
        double largest = Math.floor(mean + 0.5D) != Math.floor(most + 0.5D) ? 0.25D
                : Math.max(wholeTickVariance(mean), wholeTickVariance(most));
        return spread / INTERVALS - largest;
    }

    /** The least variance whole-tick intervals with this mean have: {@code f(1 - f)} for its fraction {@code f}. */
    private static double wholeTickVariance(double mean) {
        double fraction = mean - Math.floor(mean);
        return fraction * (1.0D - fraction);
    }
}
