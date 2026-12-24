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
    /** Ticks at which runs were counted. */
    private final RecentTimes counted = new RecentTimes(4);
    private int run;
    /** The longest run so far (intervals). */
    int longest;

    HeldRule(SubCheck rule) {
        this.rule = rule;
    }

    /** Clicks at {@code tick}; {@code nextTick}: one click, exactly a tick after another one. */
    void click(PlayerContext player, long tick, boolean nextTick) {
        run = nextTick ? run + 1 : 0;
        longest = Math.max(longest, run);
        CheckSettings s = rule.settings();
        int needed = (int) s.margin + 1;
        if (!s.enabled || run < needed || (run - needed) % REPEAT_TICKS != 0) {
            return;
        }
        int before = counted.within(tick, WINDOW_TICKS);
        counted.add(tick);
        if (before == 0) {
            rule.pass();
        } else {
            rule.failWeighted(player, FAIL_WEIGHT, run - s.margin, String.format(
                    "%d clicks in %d ticks in a row, %d such run(s) before within %d s", run + 1, run + 1, before,
                    WINDOW_TICKS / 20));
        }
    }
}
