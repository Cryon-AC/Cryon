package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.check.SubCheck;

/**
 * Judgements in a row that a clicker's windows were too regular. The rule fails after enough of them on windows within
 * one fight, or after more over a break.
 */
final class JudgedRun {

    private final SubCheck rule;
    private final int overBreak;
    int length;
    private int oneFight;
    private int longest;

    JudgedRun(SubCheck rule, int overBreak) {
        this.rule = rule;
        this.overBreak = overBreak;
    }

    /** {@code oneFight}: {@link IntervalWindow#oneFight}. */
    void add(boolean regular, boolean oneFight) {
        length = regular ? length + 1 : 0;
        this.oneFight = regular && oneFight ? this.oneFight + 1 : 0;
        longest = Math.max(longest, length);
    }

    /** A pause ended the window: the run starts over. */
    void restart() {
        length = 0;
        oneFight = 0;
    }

    /** A break between fights: the next one's windows are not this one's, also if none in between is judged. */
    void onBreak() {
        oneFight = 0;
    }

    /** Whether the run fails with {@code needed} judgements; a shorter one is a pass, taken here. */
    boolean fails(double needed) {
        if (!rule.settings().enabled) {
            return false;
        }
        boolean fails = oneFight >= needed || length >= overBreak;
        if (!fails && length < needed) {
            rule.pass();
        }
        return fails;
    }

    int longest() {
        return longest;
    }
}
