package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/** Clicks per second: AutoClickerA over 3 and 5 seconds, AutoClickerC over half a second. O(1) a tick, no allocation. */
final class ClickRate {

    private static final int WINDOW_TICKS = 100;
    /** AutoClickerA: the shorter window (legit traces reach 21.3 clicks/s over 3 s, 25 over 1 s). */
    private static final int SHORT_TICKS = 60;
    private static final int SECOND_TICKS = 20;
    private static final int BURST_TICKS = 10;
    private static final int[] SPANS = {WINDOW_TICKS, SHORT_TICKS, SECOND_TICKS, BURST_TICKS};
    /** Ticks after a failure before the next one. */
    private static final int COOLDOWN_TICKS = 10;
    private static final int BURST_COOLDOWN_TICKS = 5;
    /** AutoClickerA: rate above the cap (clicks per second) at which a failure gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT_CPS = 5.0D;

    private final SubCheck rate;
    private final SubCheck burst;
    private final TickTimes times;
    private final int[] window = new int[WINDOW_TICKS];
    /** Clicks in each of the last {@link #SPANS}. */
    private final int[] clicks = new int[SPANS.length];
    private long ticks;
    private long nextFail;
    private long nextBurstFail;
    double mostPerSecond;
    int mostInSecond;
    int mostInBurst;

    ClickRate(SubCheck rate, SubCheck burst, TickTimes times) {
        this.rate = rate;
        this.burst = burst;
        this.times = times;
    }

    /** A tick with {@code n} clicks ended, the last one of {@link #times}. */
    void tick(PlayerContext player, int n) {
        int slot = (int) (ticks % WINDOW_TICKS);
        for (int i = 0; i < SPANS.length; i++) {
            clicks[i] += n - window[(slot + WINDOW_TICKS - SPANS[i]) % WINDOW_TICKS];
        }
        window[slot] = n;
        ticks++;
        mostInSecond = Math.max(mostInSecond, clicks[2]);
        mostInBurst = Math.max(mostInBurst, clicks[3]);
        judgeBurst(player);
        if (ticks >= SHORT_TICKS) {
            judgeRate(player);
        }
    }

    private double perSecond(int clicks, int ticks) {
        return clicks * 20.0D / times.took(ticks);
    }

    private void judgeRate(PlayerContext player) {
        double longCps = ticks >= WINDOW_TICKS ? perSecond(clicks[0], WINDOW_TICKS) : 0.0D;
        double shortCps = perSecond(clicks[1], SHORT_TICKS);
        mostPerSecond = Math.max(mostPerSecond, longCps);
        double cps = Math.max(longCps, shortCps);
        CheckSettings s = rate.settings();
        if (cps > s.margin && perSecond(clicks[2], SECOND_TICKS) > s.margin) {
            if (ticks >= nextFail && s.enabled) {
                nextFail = ticks + COOLDOWN_TICKS;
                double excess = cps - s.margin;
                rate.failWeighted(player, 1.0D + Math.min(1.0D, excess / FULL_WEIGHT_AT_CPS), excess,
                        String.format("%.1f clicks/s over %d s, %d in the last second", cps,
                                (shortCps > longCps ? SHORT_TICKS : WINDOW_TICKS) / 20, clicks[2]));
            }
        } else if (ticks % SECOND_TICKS == 0L) {
            rate.pass();
        }
    }

    private void judgeBurst(PlayerContext player) {
        double cps = perSecond(clicks[3], BURST_TICKS);
        CheckSettings s = burst.settings();
        if (!(cps > s.margin)) {
            burst.pass();
        } else if (ticks >= nextBurstFail && s.enabled) {
            nextBurstFail = ticks + BURST_COOLDOWN_TICKS;
            double excess = cps - s.margin;
            burst.failWeighted(player, 1.0D + Math.min(1.0D, excess / s.margin), excess,
                    String.format("%d clicks in %d ticks (%.0f clicks/s)", clicks[3], BURST_TICKS, cps));
        }
    }

    /** Clicks in the last second of client time: its last 19 ended ticks and {@code current}, those of the open one. */
    int inLastSecond(int current) {
        return clicks[2] - window[(int) ((ticks + WINDOW_TICKS - SECOND_TICKS) % WINDOW_TICKS)] + current;
    }

    /** Clicks in the last 20 ended ticks. */
    int inEndedSecond() {
        return clicks[2];
    }
}
