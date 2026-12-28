package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.RecentTimes;

/** AutoClickerI: runs of single clicks in consecutive ticks, a clicker held down for moments. O(1), no allocation. */
final class HeldRule {

    /** Ticks within which a second counted run fails, and ticks of one run that count once more. */
    private static final int WINDOW_TICKS = 400;
    private static final int REPEAT_TICKS = 20;
    /** Buffer weight of a failure; a second run within the window is the evidence, so it confirms. */
    static final double FAIL_WEIGHT = 2.5D;

    private final SubCheck rule;
    private final TickTimes times;
    /** Ticks at which runs were counted. */
    private final RecentTimes counted = new RecentTimes(4);
    private int run;
    /** The run's length to count it at next, if that is more than the margin asks for. */
    private int due;
    /** Clicks in the last tick that had any. */
    private int before;
    /** The longest run so far (intervals). */
    int longest;

    HeldRule(SubCheck rule, TickTimes times) {
        this.rule = rule;
        this.times = times;
    }

    /** {@code clicks} at {@code tick}; {@code nextTick}: exactly a tick after the last ones. */
    void click(PlayerContext player, long tick, int clicks, boolean nextTick) {
        run = nextTick && clicks == 1 && before == 1 ? run + 1 : 0;
        before = clicks;
        due = run == 0 ? 0 : due;
        longest = Math.max(longest, run);
        CheckSettings s = rule.settings();
        int needed = (int) s.margin + 1;
        // With the slow timer after a freeze a hand's 17 clicks a second are one in every tick too.
        if (!s.enabled || run < Math.max(needed, due) || times.slow()) {
            return;
        }
        due = run + REPEAT_TICKS;
        int others = counted.within(tick, WINDOW_TICKS);
        counted.add(tick);
        if (others == 0) {
            rule.pass();
        } else {
            rule.failWeighted(player, FAIL_WEIGHT, run - s.margin, String.format(
                    "%d clicks in %d ticks in a row, %d such run(s) before within %d s", run + 1, run + 1, others,
                    WINDOW_TICKS / 20));
        }
    }
}
