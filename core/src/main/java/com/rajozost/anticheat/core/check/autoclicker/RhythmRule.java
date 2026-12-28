package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * AutoClickerB: among the last 300 intervals a 2-tick gap comes less often after another 2-tick gap than its share of
 * the 1- and 2-tick gaps says. O(1), no allocation.
 */
final class RhythmRule {

    static final int INTERVALS = 300;
    private static final int STEP = 20;
    /** Fewest 2-tick gaps followed by a 1- or 2-tick gap in the window for a judgement. */
    private static final int MIN_PAIRS = 40;
    /** Judgements in a row before a failure over a break (880 intervals). */
    private static final int LONG_RUN = 30;

    /** What an interval is: another gap, or one of 1 or 2 ticks; one of those after a 2-tick gap. */
    private static final int OTHER = 0;
    private static final int AFTER_TWO = 2;
    /** Set for a 2-tick gap that was one frame's two ticks ({@link ClickInterval#read}), not the clicker's gap. */
    private static final int FRAME = 8;
    /** One in this many 2-tick gaps may be a frame's; with more the rhythm is that of the frames. */
    private static final int MOST_FRAMES = 10;

    private final SubCheck rule;
    private final JudgedRun run;
    private final byte[] window = new byte[INTERVALS];
    /** How many of the window are {@link #OTHER}, 1 tick, 2 ticks, 1 tick after 2 and 2 ticks after 2. */
    private final int[] kinds = new int[5];
    private int frames;
    private long count;
    private long lastBreak;
    private int previous = -1;
    /** The lowest ratio judged so far, or NaN before the first judgement. */
    double lowest = Double.NaN;

    RhythmRule(SubCheck rule) {
        this.rule = rule;
        this.run = new JudgedRun(rule, LONG_RUN);
    }

    void onBreak() {
        lastBreak = count;
        run.onBreak();
    }

    /** One interval ({@code read}: {@link ClickInterval#read}), or -1: a pause, or a gap of unknown length, that ends a series. */
    void add(PlayerContext player, int interval, boolean read) {
        int slot = (int) (count % INTERVALS);
        if (count >= INTERVALS) {
            kinds[window[slot] & FRAME - 1]--;
            frames -= window[slot] / FRAME;
        }
        int kind = interval != 1 && interval != 2 ? OTHER : previous == 2 ? AFTER_TWO + interval : interval;
        int frame = interval == 2 && !read ? 1 : 0;
        window[slot] = (byte) (kind + FRAME * frame);
        frames += frame;
        kinds[kind]++;
        previous = interval;
        count++;
        int twoAfterTwo = kinds[AFTER_TWO + 2];
        int afterTwo = kinds[AFTER_TWO + 1] + twoAfterTwo;
        if (count < INTERVALS || count % STEP != 0L || afterTwo < MIN_PAIRS) {
            return;
        }
        int twos = kinds[2] + twoAfterTwo;
        if (frames * MOST_FRAMES > twos) {
            return;
        }
        double share = (double) twos / (INTERVALS - kinds[OTHER]);
        double ratio = (double) twoAfterTwo / afterTwo / share;
        lowest = lowest <= ratio ? lowest : ratio;
        CheckSettings s = rule.settings();
        run.add(ratio <= s.margin, count - lastBreak >= INTERVALS);
        if (run.fails(1.0D)) {
            rule.failWeighted(player, 1.0D, s.margin - ratio, String.format(
                    "2-tick gap after a 2-tick gap %d of %d times, %.0f%% of the %.0f%% expected", twoAfterTwo, afterTwo,
                    ratio * 100.0D, share * 100.0D));
        }
    }
}
