package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.CombatEvidence;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * AutoClickerA (sustained click rate above a cap), AutoClickerB (click rhythm), AutoClickerC (short bursts) and
 * AutoClickerD (fast, even clicking) and AutoClickerE (fast clicking with no outlier gaps) for one player.
 * Counts {@link PlayerContext#clicksThisTick()} per client tick, so lag, packet bursts and frozen clients never change
 * the rate: a client tick is 50 ms of the client's own time. See {@code docs/checks/autoclicker.md}.
 *
 * <p>Every {@link #STEP_TICKS} ticks the clicks of the last {@link #WINDOW_TICKS} ticks are averaged; a rate above
 * {@code margin} clicks per second fails that step. Short bursts (a human double click, a jitter) average out over the
 * five seconds.
 *
 * <p>AutoClickerB looks at the last {@link #RHYTHM_INTERVALS} click intervals. Of the 1- and 2-tick intervals, a share
 * {@code p} are 2 ticks; a human follows a 2-tick gap with another one at a rate near {@code p}. A clicker that spaces
 * its clicks to hit a target rate avoids two slow gaps in a row: when the rate after a 2-tick gap falls to
 * {@code margin} times {@code p} or less, that step fails.
 *
 * <p>AutoClickerC catches short bursts: more than {@code margin} clicks per second over the last {@link #BURST_TICKS}
 * ticks fails at once (at most every {@link #BURST_COOLDOWN_TICKS} ticks, weight 1-2 with 2 at twice the margin), so
 * 100 clicks per second alerts after 5 ticks and is confirmed after 10. Attacks without an
 * arm swing count as clicks too.
 *
 * <p>AutoClickerD catches fast, even clicking: of the last {@link #EVEN_INTERVALS} click intervals, a share above
 * {@code margin} is exactly one tick. That is a click in every tick at 18-20 clicks per second; a hand that fast is not
 * that even (a jitter of a few milliseconds puts a click in the same or the tick after next), and a butterfly or drag
 * click lands several clicks in one tick. Judged every {@link #EVEN_STEP} intervals.
 *
 * <p>AutoClickerE catches randomised clickers below AutoClickerD's rate: clicks are only seen per client tick, so the
 * shape statistics other anticheats use (deviation, kurtosis, skewness) all reduce to one question at 1.8.9's
 * resolution: does every gap lie on the two whole ticks around the mean? At {@link #TIGHT_MIN_CPS}+ clicks per second
 * a hand always adds a double click (0) or a long gap (3+ ticks) within 100 intervals; a clicker that randomises a
 * few milliseconds around its delay never does. {@link #TIGHT_RUN} tight judgements in a row (140 intervals) fail.
 *
 * <p>AutoClickerF is AutoClickerE over the player's whole history: every E window at {@link #TIGHT_MIN_CPS}+ clicks/s
 * counts, and one with at most {@link #NEAR_TIGHT_OUTLIERS} outliers is near-tight. Clickers that add a rare long gap
 * (Vape Extra) are never tight five times in a row, but are near-tight in 16-41 % of their windows; a hand in 2-3 %.
 * The counts of earlier sessions come from the long-term profile ({@link #setLongTermClicks}); once
 * {@link #LONG_TERM_MIN_WINDOWS} windows are known, every {@link #LONG_TERM_STEP} new fast windows of this session judge
 * the share against {@code margin}.
 */
public final class AutoClickerChecks implements PlayerContext.TickListener {

    static final int WINDOW_TICKS = 100;
    static final int STEP_TICKS = 20;
    /** Click gaps longer than this (ticks) end a click series; they are pauses, not intervals. */
    static final int MAX_INTERVAL_TICKS = 20;
    /** Rate above the cap (clicks per second) at which a failed step gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT_CPS = 5.0D;
    /** AutoClickerC: ticks of the burst window, and ticks after a failure before the next one. */
    static final int BURST_TICKS = 10;
    static final int BURST_COOLDOWN_TICKS = 5;
    /** AutoClickerB: click intervals judged at once, and how many new ones between two judgements. */
    static final int RHYTHM_INTERVALS = 300;
    static final int RHYTHM_STEP = 20;
    /** AutoClickerB: fewest 2-tick gaps followed by a 1- or 2-tick gap in the window for a judgement. */
    static final int RHYTHM_MIN_PAIRS = 40;
    /** AutoClickerD: click intervals judged at once, and how many new ones between two judgements. */
    static final int EVEN_INTERVALS = 100;
    static final int EVEN_STEP = 10;
    /** A pause this long (ticks) clears the AutoClickerE window and its run of tight judgements. */
    static final int PAUSE_RESET_TICKS = 60;
    /**
     * A pause this long (ticks) also clears the AutoClickerB and AutoClickerD windows. They keep their intervals over
     * shorter pauses, so fights of fewer than 100 or 300 clicks with breaks between them are still judged together;
     * D's newest-10 rule keeps a clicker turned off before the pause from failing the next human clicks.
     */
    static final int SERIES_EXPIRY_TICKS = 600;
    /** AutoClickerE: lowest mean rate (clicks per second) of a judged window. */
    static final double TIGHT_MIN_CPS = 12.5D;
    /** AutoClickerE: tight judgements in a row before a failure (legit traces at most 4). */
    static final int TIGHT_RUN = 5;
    /** AutoClickerF: most outliers of 100 in a near-tight window. */
    static final int NEAR_TIGHT_OUTLIERS = 2;
    /** AutoClickerF: fast windows (all sessions) before a judgement; 60 independent windows of 100 intervals. */
    public static final long LONG_TERM_MIN_WINDOWS = 600L;
    /** AutoClickerF: new fast windows of this session between two judgements. */
    static final int LONG_TERM_STEP = 50;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final int[] window = new int[WINDOW_TICKS];
    private int windowClicks;
    private long ticks;
    private long clicks;
    private int secondClicks;
    private int maxSecondClicks;
    private double maxWindowCps;
    private long lastClickTick = -1;
    private final long[] intervals = new long[MAX_INTERVAL_TICKS + 1];

    private final boolean[] fast = new boolean[RHYTHM_INTERVALS];
    private final boolean[] slow = new boolean[RHYTHM_INTERVALS];
    private final boolean[] afterSlow = new boolean[RHYTHM_INTERVALS];
    private final boolean[] slowAfterSlow = new boolean[RHYTHM_INTERVALS];
    private int fastCount;
    private int slowCount;
    private int afterSlowCount;
    private int slowAfterSlowCount;
    private long rhythmIntervals;
    private int previousInterval = -1;
    private double minRhythmRatio = Double.NaN;

    private final boolean[] oneTick = new boolean[EVEN_INTERVALS];
    private int oneTickCount;
    private long evenIntervals;
    /** AutoClickerD: intervals since the last pause of {@link #PAUSE_RESET_TICKS}+; judged once the newest 10 are. */
    private int evenSincePause;
    private int maxOneTick;

    /** AutoClickerE: the last {@link #EVEN_INTERVALS} intervals (ticks, 0..20), their histogram and sum. */
    private final byte[] tightWindow = new byte[EVEN_INTERVALS];
    private final int[] tightHistogram = new int[MAX_INTERVAL_TICKS + 2];
    private int tightSum;
    private long tightIntervals;
    private int tightRun;
    private int maxTightRun;

    private final int[] burst = new int[BURST_TICKS];
    private int burstClicks;
    private int maxBurstClicks;
    private long nextBurstFail;

    /** AutoClickerF: fast and near-tight windows of earlier sessions (set from the profile, any thread) and this one. */
    private volatile long priorFastWindows;
    private volatile long priorNearTightWindows;
    private long fastWindows;
    private long nearTightWindows;

    private final double[] buffer = new double[6];
    private final int[] violations = new int[6];
    private final long[] failures = new long[6];

    public AutoClickerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        // An attack is always a click (clickMouse), also when its swing was excluded as a dig or place swing.
        int n = Math.max(player.clicksThisTick(), player.attacksThisTick());
        int slot = (int) (ticks % WINDOW_TICKS);
        windowClicks += n - window[slot];
        window[slot] = n;
        if (ticks >= STEP_TICKS) {
            secondClicks -= window[(int) ((ticks - STEP_TICKS) % WINDOW_TICKS)];
        }
        secondClicks += n;
        maxSecondClicks = Math.max(maxSecondClicks, secondClicks);
        burst(player, n);
        if (n > 0) {
            clicks += n;
            if (lastClickTick >= 0 && ticks - lastClickTick <= MAX_INTERVAL_TICKS) {
                intervals[(int) (ticks - lastClickTick)]++;
                rhythm(player, (int) (ticks - lastClickTick));
            } else if (lastClickTick >= 0) {
                long pause = ticks - lastClickTick;
                if (pause >= SERIES_EXPIRY_TICKS) {
                    clearSeries();
                } else if (pause >= PAUSE_RESET_TICKS) {
                    clearTight();
                    evenSincePause = 0;
                }
                rhythm(player, -1);
            }
            // Several clicks in one tick are zero-tick intervals.
            intervals[0] += n - 1;
            for (int k = 1; k < n; k++) {
                rhythm(player, 0);
            }
            lastClickTick = ticks;
        }
        ticks++;
        if (ticks < WINDOW_TICKS || ticks % STEP_TICKS != 0) {
            return;
        }
        double cps = windowClicks * 20.0D / WINDOW_TICKS;
        maxWindowCps = Math.max(maxWindowCps, cps);
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_A);
        if (!s.enabled) {
            return;
        }
        if (cps > s.margin) {
            double weight = 1.0D + Math.min(1.0D, (cps - s.margin) / FULL_WEIGHT_AT_CPS);
            fail(player, CheckType.AUTOCLICKER_A, s, weight, cps - s.margin,
                    String.format("%.1f clicks/s over %d s", cps, WINDOW_TICKS / 20));
        } else {
            pass(CheckType.AUTOCLICKER_A, s);
        }
    }

    private void burst(PlayerContext player, int n) {
        int slot = (int) (ticks % BURST_TICKS);
        burstClicks += n - burst[slot];
        burst[slot] = n;
        maxBurstClicks = Math.max(maxBurstClicks, burstClicks);
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_C);
        if (!s.enabled) {
            return;
        }
        double cps = burstClicks * 20.0D / BURST_TICKS;
        if (cps > s.margin && ticks >= nextBurstFail) {
            nextBurstFail = ticks + BURST_COOLDOWN_TICKS;
            double weight = 1.0D + Math.min(1.0D, (cps - s.margin) / s.margin);
            fail(player, CheckType.AUTOCLICKER_C, s, weight, cps - s.margin,
                    String.format("%d clicks in %d ticks (%.0f clicks/s)", burstClicks, BURST_TICKS, cps));
        } else if (cps <= s.margin) {
            pass(CheckType.AUTOCLICKER_C, s);
        }
    }

    /** One click interval in ticks: 0 for a second click in the same tick, -1 for a pause that ends a series. */
    private void rhythm(PlayerContext player, int interval) {
        if (interval >= 0) {
            even(player, interval);
        }
        int slot = (int) (rhythmIntervals % RHYTHM_INTERVALS);
        fastCount -= fast[slot] ? 1 : 0;
        slowCount -= slow[slot] ? 1 : 0;
        afterSlowCount -= afterSlow[slot] ? 1 : 0;
        slowAfterSlowCount -= slowAfterSlow[slot] ? 1 : 0;
        fast[slot] = interval == 1 || interval == 2;
        slow[slot] = interval == 2;
        afterSlow[slot] = previousInterval == 2 && fast[slot];
        slowAfterSlow[slot] = previousInterval == 2 && slow[slot];
        fastCount += fast[slot] ? 1 : 0;
        slowCount += slow[slot] ? 1 : 0;
        afterSlowCount += afterSlow[slot] ? 1 : 0;
        slowAfterSlowCount += slowAfterSlow[slot] ? 1 : 0;
        previousInterval = interval;
        rhythmIntervals++;
        if (rhythmIntervals < RHYTHM_INTERVALS || rhythmIntervals % RHYTHM_STEP != 0
                || afterSlowCount < RHYTHM_MIN_PAIRS) {
            return;
        }
        double share = (double) slowCount / fastCount;
        double ratio = (double) slowAfterSlowCount / afterSlowCount / share;
        minRhythmRatio = Double.isNaN(minRhythmRatio) ? ratio : Math.min(minRhythmRatio, ratio);
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_B);
        if (!s.enabled) {
            return;
        }
        if (ratio <= s.margin) {
            fail(player, CheckType.AUTOCLICKER_B, s, 1.0D, s.margin - ratio, String.format(
                    "2-tick gap after a 2-tick gap %d of %d times, %.0f%% of the %.0f%% expected",
                    slowAfterSlowCount, afterSlowCount, ratio * 100.0D, share * 100.0D));
        } else {
            pass(CheckType.AUTOCLICKER_B, s);
        }
    }

    /** Clears the AutoClickerB, D and E interval windows after a long pause. O(window), no allocation. */
    private void clearSeries() {
        Arrays.fill(fast, false);
        Arrays.fill(slow, false);
        Arrays.fill(afterSlow, false);
        Arrays.fill(slowAfterSlow, false);
        fastCount = 0;
        slowCount = 0;
        afterSlowCount = 0;
        slowAfterSlowCount = 0;
        rhythmIntervals = 0;
        previousInterval = -1;
        Arrays.fill(oneTick, false);
        oneTickCount = 0;
        evenIntervals = 0;
        evenSincePause = 0;
        clearTight();
    }

    /** Clears the AutoClickerE window and run (judged only once 100 new intervals are in it). No allocation. */
    private void clearTight() {
        tightIntervals = 0;
        Arrays.fill(tightWindow, (byte) 0);
        Arrays.fill(tightHistogram, 0);
        tightSum = 0;
        tightRun = 0;
    }

    /** AutoClickerD and AutoClickerE: one click interval within a series, in ticks (0..20). */
    private void even(PlayerContext player, int interval) {
        boolean one = interval == 1;
        int slot = (int) (evenIntervals % EVEN_INTERVALS);
        oneTickCount += (one ? 1 : 0) - (oneTick[slot] ? 1 : 0);
        oneTick[slot] = one;
        int tightSlot = (int) (tightIntervals % EVEN_INTERVALS);
        if (tightIntervals >= EVEN_INTERVALS) {
            tightHistogram[tightWindow[tightSlot]]--;
            tightSum -= tightWindow[tightSlot];
        }
        tightWindow[tightSlot] = (byte) interval;
        tightHistogram[interval]++;
        tightSum += interval;
        tightIntervals++;
        evenIntervals++;
        evenSincePause = Math.min(EVEN_STEP, evenSincePause + 1);
        if (tightIntervals >= EVEN_INTERVALS && tightIntervals % EVEN_STEP == 0) {
            tight(player);
        }
        if (evenIntervals < EVEN_INTERVALS || evenIntervals % EVEN_STEP != 0 || evenSincePause < EVEN_STEP) {
            return;
        }
        maxOneTick = Math.max(maxOneTick, oneTickCount);
        player.evidence().offer(CombatEvidence.Signal.CLICK_EVEN, (double) oneTickCount / EVEN_INTERVALS);
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_D);
        if (!s.enabled) {
            return;
        }
        // The newest EVEN_STEP intervals must be as even on their own: older ones only confirm it, so clicking that
        // turned human stops failing at once instead of after the whole window has passed.
        int recent = 0;
        for (int k = 1; k <= EVEN_STEP; k++) {
            recent += oneTick[(int) ((evenIntervals - k) % EVEN_INTERVALS)] ? 1 : 0;
        }
        double share = (double) oneTickCount / EVEN_INTERVALS;
        if (share > s.margin && recent > s.margin * EVEN_STEP) {
            // Full weight at a click in every tick (share 1).
            double weight = 1.0D + Math.min(1.0D, (share - s.margin) / Math.max(1e-9, 1.0D - s.margin));
            fail(player, CheckType.AUTOCLICKER_D, s, weight, share - s.margin, String.format(
                    "%d of the last %d click intervals exactly 1 tick", oneTickCount, EVEN_INTERVALS));
        } else {
            pass(CheckType.AUTOCLICKER_D, s);
        }
    }

    /**
     * AutoClickerE, every {@link #EVEN_STEP} intervals once the window is full: the mean rate is at least
     * {@link #TIGHT_MIN_CPS} and at most {@code margin} of the 100 intervals lie outside {@code floor(mean)} and
     * {@code floor(mean) + 1} ticks. O(1): the histogram is kept as intervals come and go.
     */
    private void tight(PlayerContext player) {
        // Mean interval in ticks is tightSum / 100; a rate of c clicks per second is a mean of 20 / c ticks.
        boolean fast = tightSum * TIGHT_MIN_CPS <= 20.0D * EVEN_INTERVALS;
        int low = tightSum / EVEN_INTERVALS;
        int outliers = EVEN_INTERVALS - tightHistogram[low] - tightHistogram[low + 1];
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_E);
        if (fast && outliers <= s.margin) {
            tightRun++;
        } else {
            tightRun = 0;
        }
        maxTightRun = Math.max(maxTightRun, tightRun);
        if (fast) {
            longTerm(player, outliers <= NEAR_TIGHT_OUTLIERS);
        }
        if (!s.enabled) {
            return;
        }
        if (tightRun >= TIGHT_RUN) {
            fail(player, CheckType.AUTOCLICKER_E, s, 1.0D, tightRun - TIGHT_RUN + 1, String.format(
                    "%d click intervals in a row only %d or %d ticks (%.1f clicks/s)",
                    EVEN_INTERVALS + (tightRun - 1) * EVEN_STEP, low, low + 1,
                    tightSum == 0 ? 20.0D : 20.0D * EVEN_INTERVALS / tightSum));
        } else {
            pass(CheckType.AUTOCLICKER_E, s);
        }
    }

    /** AutoClickerF: one fast window of this session, judged with all earlier ones every {@link #LONG_TERM_STEP}. */
    private void longTerm(PlayerContext player, boolean nearTight) {
        fastWindows++;
        if (nearTight) {
            nearTightWindows++;
        }
        long total = priorFastWindows + fastWindows;
        // Every LONG_TERM_STEP windows of all sessions, so sessions shorter than the step are judged too.
        if (total % LONG_TERM_STEP != 0 || total < LONG_TERM_MIN_WINDOWS) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_F);
        if (!s.enabled) {
            return;
        }
        long near = priorNearTightWindows + nearTightWindows;
        double share = (double) near / total;
        if (share > s.margin) {
            double weight = 1.0D + Math.min(1.0D, (share - s.margin) / Math.max(1e-9, s.margin));
            fail(player, CheckType.AUTOCLICKER_F, s, weight, share - s.margin, String.format(
                    "%.0f%% of %d fast click windows (all sessions) have at most %d outlier gaps; this session %d of %d",
                    share * 100.0D, total, NEAR_TIGHT_OUTLIERS, nearTightWindows, fastWindows));
        } else {
            pass(CheckType.AUTOCLICKER_F, s);
        }
    }

    /** AutoClickerF: the fast and near-tight windows of the player's earlier sessions (long-term profile). */
    public void setLongTermClicks(long fast, long nearTight) {
        priorFastWindows = Math.max(0L, fast);
        priorNearTightWindows = Math.max(0L, Math.min(nearTight, fast));
    }

    /** AutoClickerF: windows of 100 intervals at 12.5+ clicks/s judged in this session. */
    public long fastWindows() {
        return fastWindows;
    }

    /** AutoClickerF: of {@link #fastWindows()}, those with at most {@link #NEAR_TIGHT_OUTLIERS} outliers. */
    public long nearTightWindows() {
        return nearTightWindows;
    }

    private void fail(PlayerContext player, CheckType type, CheckSettings s, double weight, double excess,
            String detail) {
        int i = type.ordinal() - CheckType.AUTOCLICKER_A.ordinal();
        failures[i]++;
        buffer[i] = Math.min(2.0D * s.threshold, buffer[i] + weight);
        boolean confirmed = buffer[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        sink.onViolation(new Violation(type, player.uuid(), player.name(), (int) failures[i], confirmed, buffer[i],
                excess, detail, player.latency().medianRttNanos()));
    }

    private void pass(CheckType type, CheckSettings s) {
        int i = type.ordinal() - CheckType.AUTOCLICKER_A.ordinal();
        buffer[i] = Math.max(0.0D, buffer[i] - s.decay);
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOCLICKER_A || type == CheckType.AUTOCLICKER_B || type == CheckType.AUTOCLICKER_C
                || type == CheckType.AUTOCLICKER_D || type == CheckType.AUTOCLICKER_E
                || type == CheckType.AUTOCLICKER_F;
    }

    private static void require(CheckType type) {
        if (!judges(type)) {
            throw new IllegalArgumentException(type.id() + " is not an autoclicker check");
        }
    }

    public double buffer(CheckType type) {
        require(type);
        return buffer[type.ordinal() - CheckType.AUTOCLICKER_A.ordinal()];
    }

    public int violations(CheckType type) {
        require(type);
        return violations[type.ordinal() - CheckType.AUTOCLICKER_A.ordinal()];
    }

    public long failures(CheckType type) {
        require(type);
        return failures[type.ordinal() - CheckType.AUTOCLICKER_A.ordinal()];
    }

    public long clicks() {
        return clicks;
    }

    public long ticks() {
        return ticks;
    }

    /** Most clicks in any 20 ticks. */
    public int maxSecondClicks() {
        return maxSecondClicks;
    }

    /** Most clicks in any {@link #BURST_TICKS} ticks. */
    public int maxBurstClicks() {
        return maxBurstClicks;
    }

    /** AutoClickerD: most 1-tick intervals among {@link #EVEN_INTERVALS} in a judged window (0 before the first). */
    public int maxOneTickIntervals() {
        return maxOneTick;
    }

    /**
     * Network thread, between two client ticks: clicks in the last second of client time, i.e. the last
     * {@code STEP_TICKS - 1} ended ticks plus {@code current}, the clicks of the tick still open. Used by the CPS cap.
     */
    public int clicksLastSecond(int current) {
        int ended = secondClicks;
        if (ticks >= STEP_TICKS) {
            ended -= window[(int) ((ticks - STEP_TICKS) % WINDOW_TICKS)];
        }
        return ended + current;
    }

    /** AutoClickerE: most tight judgements in a row so far. */
    public int maxTightRun() {
        return maxTightRun;
    }

    /** Highest average rate over a judged window (clicks per second). */
    public double maxWindowCps() {
        return maxWindowCps;
    }

    /**
     * Lowest AutoClickerB ratio judged so far (rate of a 2-tick gap after a 2-tick gap over the share of 2-tick gaps),
     * or NaN before the first judgement.
     */
    public double minRhythmRatio() {
        return minRhythmRatio;
    }

    /** Count of click intervals of {@code i} ticks within a click series ({@code 0..MAX_INTERVAL_TICKS}). */
    public long interval(int i) {
        return intervals[i];
    }
}
