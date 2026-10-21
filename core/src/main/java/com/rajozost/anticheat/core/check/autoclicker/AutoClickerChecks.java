package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * AutoClickerA (sustained click rate above a cap) for one player, plus click statistics for the rhythm checks to come.
 * Counts {@link PlayerContext#clicksThisTick()} per client tick, so lag, packet bursts and frozen clients never change
 * the rate: a client tick is 50 ms of the client's own time. See {@code docs/checks/autoclicker.md}.
 *
 * <p>Every {@link #STEP_TICKS} ticks the clicks of the last {@link #WINDOW_TICKS} ticks are averaged; a rate above
 * {@code margin} clicks per second fails that step. Short bursts (a human double click, a jitter) average out over the
 * five seconds.
 */
public final class AutoClickerChecks implements PlayerContext.TickListener {

    static final int WINDOW_TICKS = 100;
    static final int STEP_TICKS = 20;
    /** Click gaps longer than this (ticks) end a click series; they are pauses, not intervals. */
    static final int MAX_INTERVAL_TICKS = 20;
    /** Rate above the cap (clicks per second) at which a failed step gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT_CPS = 5.0D;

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

    private double buffer;
    private int violations;
    private long failures;

    public AutoClickerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int n = player.clicksThisTick();
        int slot = (int) (ticks % WINDOW_TICKS);
        windowClicks += n - window[slot];
        window[slot] = n;
        if (ticks >= STEP_TICKS) {
            secondClicks -= window[(int) ((ticks - STEP_TICKS) % WINDOW_TICKS)];
        }
        secondClicks += n;
        maxSecondClicks = Math.max(maxSecondClicks, secondClicks);
        if (n > 0) {
            clicks += n;
            if (lastClickTick >= 0 && ticks - lastClickTick <= MAX_INTERVAL_TICKS) {
                intervals[(int) (ticks - lastClickTick)]++;
            }
            // Several clicks in one tick are zero-tick intervals.
            intervals[0] += n - 1;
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
            failures++;
            double weight = 1.0D + Math.min(1.0D, (cps - s.margin) / FULL_WEIGHT_AT_CPS);
            buffer = Math.min(2.0D * s.threshold, buffer + weight);
            boolean confirmed = buffer >= s.threshold;
            if (confirmed) {
                violations++;
            }
            sink.onViolation(new Violation(CheckType.AUTOCLICKER_A, player.uuid(), player.name(), (int) failures,
                    confirmed, buffer, cps - s.margin, String.format("%.1f clicks/s over %d s", cps,
                    WINDOW_TICKS / 20), player.latency().medianRttNanos()));
        } else {
            buffer = Math.max(0.0D, buffer - s.decay);
        }
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOCLICKER_A;
    }

    private static void require(CheckType type) {
        if (!judges(type)) {
            throw new IllegalArgumentException(type.id() + " is not an autoclicker check");
        }
    }

    public double buffer(CheckType type) {
        require(type);
        return buffer;
    }

    public int violations(CheckType type) {
        require(type);
        return violations;
    }

    public long failures(CheckType type) {
        require(type);
        return failures;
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

    /** Highest average rate over a judged window (clicks per second). */
    public double maxWindowCps() {
        return maxWindowCps;
    }

    /** Count of click intervals of {@code i} ticks within a click series ({@code 0..MAX_INTERVAL_TICKS}). */
    public long interval(int i) {
        return intervals[i];
    }
}
