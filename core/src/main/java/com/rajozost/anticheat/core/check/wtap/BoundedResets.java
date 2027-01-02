package com.rajozost.anticheat.core.check.wtap;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

/**
 * WTapF: sprint resets in a row that all stop at most {@value #MAX_DELAY} ticks after the first sprinting hit on a
 * player and start again at most {@value #MAX_UP} ticks after the stop. A module that draws both never leaves its
 * bounds; a hand now and then skips a hit, is late or holds W up longer. From {@code margin} in a row every further one
 * fails. Measured numbers: {@code docs/checks/wtap.md}.
 */
final class BoundedResets {

    static final int MAX_DELAY = 3;
    static final int MAX_UP = 3;

    private final SubCheck check;
    private int run;
    private int best;

    BoundedResets(SubCheck check) {
        this.check = check;
    }

    /** Any reset after a hit on a player, also one not judged since ticks may be missing: too long is too long. */
    void seen(long delay, long up) {
        if (delay > MAX_DELAY || delay >= 0L && up > MAX_UP) {
            run = 0;
        }
    }

    /**
     * One judged reset, after {@link #seen}: {@code delay} ticks from the hit to the stop, {@code up} from the stop to the
     * start.
     */
    void judge(PlayerContext player, CheckSettings s, ViolationSink sink, long delay, long up) {
        if (!s.enabled) {
            run = 0;
            return;
        }
        if (delay > MAX_DELAY || up > MAX_UP) {
            check.pass(s);
            return;
        }
        run++;
        best = Math.max(best, run);
        if (run >= s.margin) {
            check.fail(player, s, sink, 0.0D, String.format("stopped sprinting 0-%d ticks after the hit and started "
                    + "again 1-%d ticks later, %d resets in a row", MAX_DELAY, MAX_UP, run));
        } else {
            check.pass(s);
        }
    }

    /** Most judged resets in a row inside the bounds. */
    int best() {
        return best;
    }
}
