package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.CombatEvidence;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * AutoClickerA (sustained click rate above a cap), AutoClickerB (click rhythm), AutoClickerC (short bursts) and
 * AutoClickerD (fast, even clicking), AutoClickerE (fast clicking with no outlier gaps), AutoClickerF (E over all
 * sessions), AutoClickerG (steady clicking below 10.5 clicks/s), AutoClickerH (gaps between fixed bounds),
 * AutoClickerI (a clicker held for moments) and AutoClickerJ (slow gaps that stop dead at a fixed longest gap).
 * Counts {@link PlayerContext#clicksThisTick()} per client tick, so lag, packet bursts and frozen clients never change
 * the rate: a client tick is 50 ms of the client's own time. See {@code docs/checks/autoclicker.md}.
 *
 * <p>AutoClickerA: every tick the clicks of the last {@link #WINDOW_TICKS} and {@link #SHORT_TICKS} ticks are
 * averaged; a rate above {@code margin} clicks per second over either fails, at most every {@link #RATE_COOLDOWN_TICKS}
 * ticks, but only while the last {@link #STEP_TICKS} ticks are above it too: a clicker switched on for a few seconds
 * is flagged while it runs, and the flags stop once it is off. A pass is counted every {@link #STEP_TICKS} ticks. Short
 * bursts (a human double click, a jitter) average out over three seconds.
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
 * few milliseconds around its delay never does. {@link #TIGHT_RUN} tight judgements in a row (140 intervals) fail. The
 * window and run outlast pauses (up to {@link #SERIES_EXPIRY_TICKS}) while the window's mean gap is 1 tick or more
 * (20 clicks/s or less), so a clicker used in combos shorter than 140 intervals is judged; a pause of
 * {@link #PAUSE_RESET_TICKS}+ ticks only restarts the judgement step, so every judgement of the clicking after it falls
 * where it did when the pause still started E over. Faster windows (band 0-1: drag and butterfly) still start over
 * after such a pause, as before: only their own series is judged.
 *
 * <p>AutoClickerF is AutoClickerE over the player's whole history: every E window at {@link #TIGHT_MIN_CPS}+ clicks/s
 * counts, and one with at most {@link #NEAR_TIGHT_OUTLIERS} outliers is near-tight. Clickers that add a rare long gap
 * (Vape Extra) are never tight five times in a row, but are near-tight in 16-41 % of their windows; a hand in 2-3 %.
 * The counts of earlier sessions come from the long-term profile ({@link #setLongTermClicks}); once
 * {@link #LONG_TERM_MIN_WINDOWS} windows are known, every {@link #LONG_TERM_STEP} new fast windows of this session judge
 * the share against {@code margin}. At most {@link #LONG_TERM_MEMORY_WINDOWS} windows are judged: earlier sessions fill
 * what this session leaves of them at their own share, so hours of clean history do not dilute a clicker.
 *
 * <p>AutoClickerG is AutoClickerE below its rate: at {@link #STEADY_MIN_CPS}-{@link #STEADY_MAX_CPS} clicks per
 * second, the variance of the last 100 intervals above the least that whole ticks allow ({@code f(1 - f)} for a mean
 * with fraction {@code f}) is at most {@code margin} for {@link #STEADY_RUN} judgements in a row: a clicker with a
 * fixed delay and a few milliseconds of jitter. Above {@link #STEADY_MAX_CPS} a hand puts all gaps on 1 or 2 ticks.
 * Its window and run outlast pauses (up to {@link #SERIES_EXPIRY_TICKS}), so a clicker used in short combos is judged.
 *
 * <p>AutoClickerH catches clickers that draw each delay between fixed bounds: of consecutive blocks of
 * {@link #BOUND_BLOCK} intervals, {@code margin} in a row have the same shortest and longest interval, at least 2
 * ticks apart. A hand's longest gap differs from block to block; a bounded random delay reaches both bounds in every
 * block (Vape Extra/Extra+, Slinky jitter and butterfly). A longest gap above {@link #BOUND_TAIL_TICKS} ticks counts as
 * a bound only when reached {@link #BOUND_TAIL_MIN}+ times in the block (once or twice it is a hand's hesitation). Blocks
 * and the run outlast pauses like G's. A block during which the server itself paused
 * ({@link com.rajozost.anticheat.core.latency.LatencyTracker#serverPausedNanos}) is not judged and restarts the run.
 *
 * <p>AutoClickerI catches a clicker that is only held for a moment at a time: a run of more than {@code margin} single
 * clicks in consecutive ticks (exactly 20 clicks per second) counts, and a second counted run within
 * {@link #RUN_WINDOW_TICKS} fails. A hand reaches such a run at most once in a while; a clicker repeats it with every
 * press. A run that keeps going counts again every {@link #RUN_REPEAT_TICKS} ticks.
 *
 * <p>AutoClickerJ catches clickers that add a bounded "drop" to a fast random delay (Vape Extra/Extra+): of the last
 * {@link #SHELF_INTERVALS} intervals at {@link #SHELF_MIN_CPS}+ clicks per second, a gap of {@code g} ticks at least two
 * ticks above the most common gap holds {@link #SHELF_MIN}+ intervals and at least {@link #SHELF_RATIO} of the
 * {@code g - 1} count (a shelf), and not one interval is {@code g + 1} to {@code g + }{@link #CLIFF_TICKS} ticks (a
 * cliff). A hand's slow gaps are hesitations that thin out tick by tick; a drop drawn between fixed bounds stops dead at
 * its longest delay. {@code margin} such judgements in a row fail.
 */
public final class AutoClickerChecks implements PlayerContext.TickListener {

    static final int WINDOW_TICKS = 100;
    static final int STEP_TICKS = 20;
    /** AutoClickerA: the shorter window (legit traces reach 21.3 clicks/s over 3 s, 25 over 1 s). */
    static final int SHORT_TICKS = 60;
    /** AutoClickerA: ticks after a failure before the next one. */
    static final int RATE_COOLDOWN_TICKS = 10;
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
    /**
     * After a pause this long (ticks) AutoClickerD waits for {@link #EVEN_STEP} new intervals and AutoClickerE
     * restarts its judgement step (window and run are kept at 20 clicks/s or less). AutoClickerE, G and H keep their windows and runs:
     * a clicker switched on for combos of a few seconds with breaks between them is judged as one stream.
     */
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
    /**
     * AutoClickerF: most fast windows judged at once (about 200 independent ones). Earlier sessions fill what this
     * session leaves of it at their own share, so a long clean history cannot hide a clicker switched on later.
     */
    public static final long LONG_TERM_MEMORY_WINDOWS = 2000L;
    /** AutoClickerF: new fast windows of this session between two judgements. */
    static final int LONG_TERM_STEP = 50;
    /** AutoClickerG: rate band (clicks per second) of a judged window; above it a hand is as steady at tick level. */
    static final double STEADY_MIN_CPS = 5.0D;
    static final double STEADY_MAX_CPS = 10.5D;
    /** AutoClickerG: steady judgements in a row before a failure (170 intervals). */
    static final int STEADY_RUN = 8;
    /** AutoClickerH: intervals per block, and the fewest ticks between a block's shortest and longest interval. */
    static final int BOUND_BLOCK = 50;
    static final int BOUND_MIN_SPREAD = 2;
    /**
     * AutoClickerH: a longest gap above {@link #BOUND_TAIL_TICKS} ticks is a bound only when the block reaches it at
     * least {@link #BOUND_TAIL_MIN} times; fewer, it is a hand's hesitation (the thin tail of a smooth distribution),
     * and the block is not judged. A drawn delay reaches its upper bound again and again.
     */
    static final int BOUND_TAIL_TICKS = 4;
    static final int BOUND_TAIL_MIN = 3;
    /** AutoClickerI: ticks within which a second counted run fails, and ticks of one run that count once more. */
    static final int RUN_WINDOW_TICKS = 400;
    static final int RUN_REPEAT_TICKS = 20;
    /** AutoClickerI: buffer weight of a failure; a second run within the window is the evidence, so it confirms. */
    static final double RUN_FAIL_WEIGHT = 2.5D;
    /** AutoClickerI: counted runs remembered (ticks they were counted at). */
    private static final int RUN_EVENTS = 4;
    /** AutoClickerJ: intervals judged at once (every {@link #EVEN_STEP} new ones) and the lowest mean rate judged. */
    static final int SHELF_INTERVALS = 200;
    static final double SHELF_MIN_CPS = 10.0D;
    /** AutoClickerJ: fewest intervals at the shelf gap, and its least share of the count one tick shorter. */
    static final int SHELF_MIN = 8;
    static final double SHELF_RATIO = 0.5D;
    /** AutoClickerJ: the shelf lies at least this many ticks above the most common gap, between these gaps. */
    static final int SHELF_ABOVE_MODE = 2;
    static final int SHELF_FIRST_TICK = 3;
    static final int SHELF_LAST_TICK = 6;
    /** AutoClickerJ: ticks above the shelf with not one interval (the cliff). */
    static final int CLIFF_TICKS = 3;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final int[] window = new int[WINDOW_TICKS];
    private int windowClicks;
    private long ticks;
    private long clicks;
    private int secondClicks;
    private int shortClicks;
    private int maxSecondClicks;
    private double maxWindowCps;
    private long nextRateFail;
    private long lastClickTick = -1;
    /** Arrival of the last click's tick, and of the current one (for AutoClickerH's server pauses). */
    private long lastClickNanos;
    private long tickNanos;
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

    /** AutoClickerI: single clicks in consecutive ticks so far (intervals), the most, and when runs were counted. */
    private int run;
    private int maxRun;
    private final long[] runEvents = new long[RUN_EVENTS];
    private int runEventCount;

    /** AutoClickerE: the last {@link #EVEN_INTERVALS} intervals (ticks, 0..20), their histogram and sum. */
    private final byte[] tightWindow = new byte[EVEN_INTERVALS];
    private final int[] tightHistogram = new int[MAX_INTERVAL_TICKS + 2];
    private int tightSum;
    /** AutoClickerG: sum of the squared intervals of the AutoClickerE window. */
    private int tightSquares;
    private int steadyRun;
    private int maxSteadyRun;
    /** AutoClickerH: the open block's count, shortest and longest interval; the last closed block's; blocks in a row. */
    private int boundCount;
    private int boundMin = Integer.MAX_VALUE;
    private int boundMax;
    /** AutoClickerH: how often the open block reached its longest interval. */
    private int boundMaxCount;
    private int lastBoundMin = -1;
    private int lastBoundMax = -1;
    private int boundRun;
    private int maxBoundRun;
    /** AutoClickerH: where the open block's first interval began; blocks left unjudged for a server pause. */
    private long boundStartNanos;
    private long boundPaused;
    /** AutoClickerJ: the last {@link #SHELF_INTERVALS} intervals, their histogram and sum, and the run of judgements. */
    private final byte[] shelfWindow = new byte[SHELF_INTERVALS];
    private final int[] shelfHistogram = new int[MAX_INTERVAL_TICKS + 1];
    private int shelfSum;
    private long shelfIntervals;
    private int shelfRun;
    private int maxShelfRun;
    private int lastShelfTick;
    private long tightIntervals;
    /** AutoClickerE: intervals since the last pause of {@link #PAUSE_RESET_TICKS}+ (it is judged every 10 of them). */
    private long tightSincePause;
    /**
     * AutoClickerE: false after a pause that ended a window faster than 20 clicks/s (band 0-1, drag or butterfly);
     * then only the intervals after the pause are judged, as before issue #37.
     */
    private boolean tightAcrossPause = true;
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

    private final SubCheck[] checks = SubCheck.of(CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_B,
            CheckType.AUTOCLICKER_C, CheckType.AUTOCLICKER_D, CheckType.AUTOCLICKER_E, CheckType.AUTOCLICKER_F,
            CheckType.AUTOCLICKER_G, CheckType.AUTOCLICKER_H, CheckType.AUTOCLICKER_I, CheckType.AUTOCLICKER_J);

    public AutoClickerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tickNanos = nanos;
        // An attack is always a click (clickMouse), also when its swing was excluded as a dig or place swing.
        int n = Math.max(player.clicksThisTick(), player.attacksThisTick());
        int slot = (int) (ticks % WINDOW_TICKS);
        windowClicks += n - window[slot];
        window[slot] = n;
        if (ticks >= STEP_TICKS) {
            secondClicks -= window[(int) ((ticks - STEP_TICKS) % WINDOW_TICKS)];
        }
        if (ticks >= SHORT_TICKS) {
            shortClicks -= window[(int) ((ticks - SHORT_TICKS) % WINDOW_TICKS)];
        }
        secondClicks += n;
        shortClicks += n;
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
                    evenSincePause = 0;
                    // E keeps window and run at 20 clicks/s or less; only its step starts over (PAUSE_RESET_TICKS).
                    tightSincePause = 0;
                    tightAcrossPause = tightSum >= Math.min(tightIntervals, EVEN_INTERVALS);
                    if (!tightAcrossPause) {
                        tightRun = 0;
                    }
                }
                rhythm(player, -1);
            }
            run = n == 1 && lastClickTick >= 0 && ticks - lastClickTick == 1 ? run + 1 : 0;
            maxRun = Math.max(maxRun, run);
            heldRun(player);
            // Several clicks in one tick are zero-tick intervals.
            intervals[0] += n - 1;
            for (int k = 1; k < n; k++) {
                rhythm(player, 0);
            }
            lastClickTick = ticks;
            lastClickNanos = nanos;
        }
        ticks++;
        rate(player);
    }

    /** AutoClickerA, every tick. O(1), no allocation. */
    private void rate(PlayerContext player) {
        if (ticks < SHORT_TICKS) {
            return;
        }
        double cps = ticks >= WINDOW_TICKS ? windowClicks * 20.0D / WINDOW_TICKS : 0.0D;
        double shortCps = shortClicks * 20.0D / SHORT_TICKS;
        maxWindowCps = Math.max(maxWindowCps, cps);
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_A);
        if (!s.enabled) {
            return;
        }
        double rate = Math.max(cps, shortCps);
        if (rate > s.margin && secondClicks * 20.0D / STEP_TICKS > s.margin) {
            if (ticks >= nextRateFail) {
                nextRateFail = ticks + RATE_COOLDOWN_TICKS;
                double weight = 1.0D + Math.min(1.0D, (rate - s.margin) / FULL_WEIGHT_AT_CPS);
                fail(player, CheckType.AUTOCLICKER_A, s, weight, rate - s.margin,
                        String.format("%.1f clicks/s over %d s, %d in the last second", rate,
                                (shortCps > cps ? SHORT_TICKS : WINDOW_TICKS) / 20, secondClicks));
            }
        } else if (ticks % STEP_TICKS == 0) {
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
        shelfIntervals = 0;
        Arrays.fill(shelfWindow, (byte) 0);
        Arrays.fill(shelfHistogram, 0);
        shelfSum = 0;
        shelfRun = 0;
    }

    /** Clears the AutoClickerE/G window and runs and the AutoClickerH blocks. No allocation. */
    private void clearTight() {
        tightIntervals = 0;
        tightSincePause = 0;
        tightAcrossPause = true;
        Arrays.fill(tightWindow, (byte) 0);
        Arrays.fill(tightHistogram, 0);
        tightSum = 0;
        tightSquares = 0;
        tightRun = 0;
        steadyRun = 0;
        boundCount = 0;
        boundMin = Integer.MAX_VALUE;
        boundMax = 0;
        boundMaxCount = 0;
        lastBoundMin = -1;
        lastBoundMax = -1;
        boundRun = 0;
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
            tightSquares -= tightWindow[tightSlot] * tightWindow[tightSlot];
        }
        tightWindow[tightSlot] = (byte) interval;
        tightHistogram[interval]++;
        tightSum += interval;
        tightSquares += interval * interval;
        bound(player, interval);
        shelf(player, interval);
        tightIntervals++;
        tightSincePause++;
        evenIntervals++;
        evenSincePause = Math.min(EVEN_STEP, evenSincePause + 1);
        if (tightIntervals >= EVEN_INTERVALS && tightIntervals % EVEN_STEP == 0) {
            steady(player);
        }
        if (tightIntervals >= EVEN_INTERVALS && tightSincePause % EVEN_STEP == 0
                && (tightAcrossPause || tightSincePause >= EVEN_INTERVALS)) {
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

    /**
     * AutoClickerG, every {@link #EVEN_STEP} intervals once the window is full (also across pauses): at {@link #STEADY_MIN_CPS}-{@link #STEADY_MAX_CPS} clicks/s the
     * variance of the 100 intervals minus {@code f(1 - f)}, the least any whole-tick intervals with that mean have.
     * O(1): sum and sum of squares are kept as intervals come and go.
     */
    private void steady(PlayerContext player) {
        // Mean m = sum / 100 ticks; the band is 20 / m clicks per second.
        boolean inBand = tightSum * STEADY_MAX_CPS >= 20.0D * EVEN_INTERVALS
                && tightSum * STEADY_MIN_CPS <= 20.0D * EVEN_INTERVALS;
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_G);
        double excess = Double.NaN;
        if (inBand) {
            double mean = (double) tightSum / EVEN_INTERVALS;
            double fraction = mean - Math.floor(mean);
            excess = (double) tightSquares / EVEN_INTERVALS - mean * mean - fraction * (1.0D - fraction);
        }
        if (inBand && excess <= s.margin) {
            steadyRun++;
        } else {
            steadyRun = 0;
        }
        maxSteadyRun = Math.max(maxSteadyRun, steadyRun);
        if (!s.enabled) {
            return;
        }
        if (steadyRun >= STEADY_RUN) {
            fail(player, CheckType.AUTOCLICKER_G, s, 1.0D, s.margin - excess, String.format(
                    "%d click intervals in a row with variance %.2f over the whole-tick minimum (%.1f clicks/s)",
                    EVEN_INTERVALS + (steadyRun - 1) * EVEN_STEP, excess, 20.0D * EVEN_INTERVALS / tightSum));
        } else {
            pass(CheckType.AUTOCLICKER_G, s);
        }
    }

    /** AutoClickerH: one interval within a series (0..20 ticks); judged when a block of {@link #BOUND_BLOCK} closes. */
    private void bound(PlayerContext player, int interval) {
        if (boundCount == 0) {
            boundStartNanos = lastClickNanos;
        }
        boundMin = Math.min(boundMin, interval);
        if (interval > boundMax) {
            boundMax = interval;
            boundMaxCount = 1;
        } else if (interval == boundMax) {
            boundMaxCount++;
        }
        if (++boundCount < BOUND_BLOCK) {
            return;
        }
        if (player.latency().serverPausedNanos(boundStartNanos, tickNanos) > 0L) {
            // The server stood still during the block (GC, a slow tick): the target froze and jumped on the client and
            // the clicks around it are no rhythm of their own. The block is not judged and the run starts over.
            boundPaused++;
            boundRun = 0;
            lastBoundMin = -1;
            lastBoundMax = -1;
            boundCount = 0;
            boundMin = Integer.MAX_VALUE;
            boundMax = 0;
            boundMaxCount = 0;
            return;
        }
        // A spread of 0-1 is D and E's case; a long gap reached once is a hesitation, not a bound.
        boolean bounded = boundMax - boundMin >= BOUND_MIN_SPREAD
                && (boundMax <= BOUND_TAIL_TICKS || boundMaxCount >= BOUND_TAIL_MIN);
        boolean same = bounded && boundMin == lastBoundMin && boundMax == lastBoundMax;
        if (!bounded) {
            boundRun = 0;
        } else {
            boundRun = same ? boundRun + 1 : 1;
        }
        maxBoundRun = Math.max(maxBoundRun, boundRun);
        lastBoundMin = boundMin;
        lastBoundMax = boundMax;
        boundCount = 0;
        boundMin = Integer.MAX_VALUE;
        boundMax = 0;
        boundMaxCount = 0;
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_H);
        if (!s.enabled) {
            return;
        }
        if (boundRun >= s.margin) {
            fail(player, CheckType.AUTOCLICKER_H, s, 1.0D, boundRun - s.margin + 1, String.format(
                    "%d blocks of %d click intervals in a row all between %d and %d ticks, both reached in each",
                    boundRun, BOUND_BLOCK, lastBoundMin, lastBoundMax));
        } else {
            pass(CheckType.AUTOCLICKER_H, s);
        }
    }

    /**
     * AutoClickerJ: one interval within a series (0..20 ticks); every {@link #EVEN_STEP} once the window is full it is
     * judged. O(1) per interval, O(21) per judgement, no allocation.
     */
    private void shelf(PlayerContext player, int interval) {
        int slot = (int) (shelfIntervals % SHELF_INTERVALS);
        if (shelfIntervals >= SHELF_INTERVALS) {
            shelfHistogram[shelfWindow[slot]]--;
            shelfSum -= shelfWindow[slot];
        }
        shelfWindow[slot] = (byte) interval;
        shelfHistogram[interval]++;
        shelfSum += interval;
        shelfIntervals++;
        if (shelfIntervals < SHELF_INTERVALS || shelfIntervals % EVEN_STEP != 0) {
            return;
        }
        int shelf = shelfTick();
        shelfRun = shelf > 0 ? shelfRun + 1 : 0;
        maxShelfRun = Math.max(maxShelfRun, shelfRun);
        if (shelf > 0) {
            lastShelfTick = shelf;
        }
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_J);
        if (!s.enabled) {
            return;
        }
        if (shelf > 0 && shelfRun >= s.margin) {
            fail(player, CheckType.AUTOCLICKER_J, s, 1.0D, shelfRun - s.margin + 1, String.format(
                    "%d of %d click intervals %d ticks (%d at %d), none %d-%d ticks, %d judgements in a row",
                    shelfHistogram[shelf], SHELF_INTERVALS, shelf, shelfHistogram[shelf - 1], shelf - 1, shelf + 1,
                    shelf + CLIFF_TICKS, shelfRun));
        } else {
            pass(CheckType.AUTOCLICKER_J, s);
        }
    }

    /**
     * AutoClickerJ: the shelf gap of the window (ticks), or 0. Needs a mean rate of {@link #SHELF_MIN_CPS}+; the shelf
     * is the shortest gap {@code g} from {@link #SHELF_ABOVE_MODE} above the most common gap with at least
     * {@link #SHELF_MIN} intervals, at least {@link #SHELF_RATIO} of the {@code g - 1} count and none in the
     * {@link #CLIFF_TICKS} gaps above it.
     */
    private int shelfTick() {
        // Mean interval in ticks is shelfSum / SHELF_INTERVALS; c clicks per second is a mean of 20 / c ticks.
        if (shelfSum * SHELF_MIN_CPS > 20.0D * SHELF_INTERVALS) {
            return 0;
        }
        int mode = 0;
        for (int k = 1; k <= MAX_INTERVAL_TICKS; k++) {
            if (shelfHistogram[k] > shelfHistogram[mode]) {
                mode = k;
            }
        }
        for (int g = Math.max(SHELF_FIRST_TICK, mode + SHELF_ABOVE_MODE); g <= SHELF_LAST_TICK; g++) {
            if (shelfHistogram[g] < SHELF_MIN || shelfHistogram[g] < SHELF_RATIO * shelfHistogram[g - 1]) {
                continue;
            }
            boolean cliff = true;
            for (int k = 1; k <= CLIFF_TICKS; k++) {
                if (shelfHistogram[g + k] != 0) {
                    cliff = false;
                    break;
                }
            }
            if (cliff) {
                return g;
            }
        }
        return 0;
    }

    /** AutoClickerF: one fast window of this session, judged with all earlier ones every {@link #LONG_TERM_STEP}. */
    private void longTerm(PlayerContext player, boolean nearTight) {
        fastWindows++;
        if (nearTight) {
            nearTightWindows++;
        }
        long prior = priorFastWindows;
        long priorNear = Math.min(priorNearTightWindows, prior);
        // Every LONG_TERM_STEP windows of all sessions, so sessions shorter than the step are judged too.
        if ((prior + fastWindows) % LONG_TERM_STEP != 0) {
            return;
        }
        // Earlier sessions weigh at most LONG_TERM_MEMORY_WINDOWS less this session's windows, at their own share.
        long kept = Math.min(prior, Math.max(0L, LONG_TERM_MEMORY_WINDOWS - fastWindows));
        long total = kept + fastWindows;
        if (total < LONG_TERM_MIN_WINDOWS) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_F);
        if (!s.enabled) {
            return;
        }
        double near = (kept == prior ? priorNear : (double) priorNear * kept / prior) + nearTightWindows;
        double share = near / total;
        if (share > s.margin) {
            double weight = 1.0D + Math.min(1.0D, (share - s.margin) / Math.max(1e-9, s.margin));
            fail(player, CheckType.AUTOCLICKER_F, s, weight, share - s.margin, String.format(
                    "%.0f%% of the last %d fast click windows (all sessions) have at most %d outlier gaps; "
                            + "this session %d of %d",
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

    /** AutoClickerI: the current run of single clicks in consecutive ticks grew to {@link #run} intervals. O(1). */
    private void heldRun(PlayerContext player) {
        CheckSettings s = config.get().get(CheckType.AUTOCLICKER_I);
        int counted = (int) s.margin + 1;
        if (!s.enabled || run < counted || (run - counted) % RUN_REPEAT_TICKS != 0) {
            return;
        }
        int recent = 0;
        for (int k = 0; k < Math.min(runEventCount, RUN_EVENTS); k++) {
            recent += ticks - runEvents[k] <= RUN_WINDOW_TICKS ? 1 : 0;
        }
        runEvents[runEventCount++ % RUN_EVENTS] = ticks;
        if (runEventCount == 2 * RUN_EVENTS) {
            runEventCount = RUN_EVENTS;
        }
        if (recent == 0) {
            pass(CheckType.AUTOCLICKER_I, s);
            return;
        }
        fail(player, CheckType.AUTOCLICKER_I, s, RUN_FAIL_WEIGHT, run - s.margin, String.format(
                "%d clicks in %d ticks in a row, %d such run(s) before within %d s", run + 1, run + 1, recent,
                RUN_WINDOW_TICKS / 20));
    }

    private void fail(PlayerContext player, CheckType type, CheckSettings s, double weight, double excess,
            String detail) {
        checks[type.ordinal() - CheckType.AUTOCLICKER_A.ordinal()].failWeighted(player, s, sink, weight, excess,
                detail);
    }

    private void pass(CheckType type, CheckSettings s) {
        checks[type.ordinal() - CheckType.AUTOCLICKER_A.ordinal()].pass(s);
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOCLICKER_A || type == CheckType.AUTOCLICKER_B || type == CheckType.AUTOCLICKER_C
                || type == CheckType.AUTOCLICKER_D || type == CheckType.AUTOCLICKER_E
                || type == CheckType.AUTOCLICKER_F || type == CheckType.AUTOCLICKER_G
                || type == CheckType.AUTOCLICKER_H || type == CheckType.AUTOCLICKER_I
                || type == CheckType.AUTOCLICKER_J;
    }

    private static void require(CheckType type) {
        if (!judges(type)) {
            throw new IllegalArgumentException(type.id() + " is not an autoclicker check");
        }
    }

    public double buffer(CheckType type) {
        require(type);
        return checks[type.ordinal() - CheckType.AUTOCLICKER_A.ordinal()].buffer();
    }

    public int violations(CheckType type) {
        require(type);
        return checks[type.ordinal() - CheckType.AUTOCLICKER_A.ordinal()].violations();
    }

    public long failures(CheckType type) {
        require(type);
        return checks[type.ordinal() - CheckType.AUTOCLICKER_A.ordinal()].failures();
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

    /** AutoClickerG: most steady judgements in a row so far. */
    public int maxSteadyRun() {
        return maxSteadyRun;
    }

    /** AutoClickerH: most blocks in a row with the same bounds so far. */
    public int maxBoundRun() {
        return maxBoundRun;
    }

    /** AutoClickerH: blocks left unjudged because the server paused during them. */
    public long boundPaused() {
        return boundPaused;
    }

    /** AutoClickerJ: most shelf-and-cliff judgements in a row so far, and the shelf gap (ticks) of the last one. */
    public int maxShelfRun() {
        return maxShelfRun;
    }

    public int lastShelfTick() {
        return lastShelfTick;
    }

    /** AutoClickerI: longest run of single clicks in consecutive ticks so far (intervals). */
    public int maxHeldRun() {
        return maxRun;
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
