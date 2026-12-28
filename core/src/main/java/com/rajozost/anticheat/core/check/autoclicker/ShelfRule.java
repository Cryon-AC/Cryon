package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * AutoClickerJ: a fast delay with a bounded drop, seen in the last 200 intervals as a shelf (a gap about as common as the
 * one a tick shorter) and a cliff (none above it), of delays drawn one by one ({@link GapSpread}): two fingers in uneven
 * turns make a shelf too. O(1) per interval, O(21) per judgement and O(200) for one with a shelf, no allocation.
 */
final class ShelfRule {

    private static final int INTERVALS = 200;
    /** The lowest mean rate judged. */
    private static final double MIN_CPS = 10.0D;
    /** Fewest intervals at the shelf gap, and its least share of the count one tick shorter. */
    private static final int MIN_COUNT = 8;
    private static final double RATIO = 0.5D;
    /** The shelf lies at least this many ticks above the most common gap, between these gaps. */
    private static final int ABOVE_MODE = 2;
    private static final int FIRST_TICK = 3;
    private static final int LAST_TICK = 6;
    /** Ticks above the shelf with not one interval (the cliff). */
    private static final int CLIFF_TICKS = 3;
    /** Judgements in a row before a failure over a break (440 intervals). */
    private static final int LONG_RUN = 25;

    private final SubCheck rule;
    private final GapSpread spread;
    final JudgedRun run;
    final IntervalWindow window = new IntervalWindow(INTERVALS);
    /** Of each interval in the window whether it was the clicker's own ({@link ClickInterval#read}), and those of each length. */
    private final boolean[] read = new boolean[INTERVALS];
    private final int[] own = new int[ClickInterval.MAX_TICKS + 1];
    /**
     * Intervals seen when the last one of unknown length came: a window that holds it is not judged, since leaving it
     * out could make the rest look more even than they were.
     */
    private long unknownAt = -INTERVALS;

    ShelfRule(SubCheck rule, GapSpread spread) {
        this.rule = rule;
        this.spread = spread;
        this.run = new JudgedRun(rule, LONG_RUN);
    }

    void onBreak() {
        window.onBreak();
        run.onBreak();
    }

    void add(PlayerContext player, ClickInterval i) {
        if (!i.known()) {
            unknownAt = window.count;
            return;
        }
        int slot = window.slot();
        own[window.at(slot)] -= read[slot] ? 1 : 0;
        read[slot] = i.read;
        own[i.ticks] += i.read ? 1 : 0;
        window.add(i.ticks);
        if (!window.due() || window.count - unknownAt < INTERVALS) {
            return;
        }
        int shelf = shelfTick(window.histogram);
        run.add(shelf > 0 && spread.drawnWide(INTERVALS), window.oneFight());
        CheckSettings s = rule.settings();
        if (run.fails(s.margin)) {
            rule.failWeighted(player, 1.0D, run.length - s.margin + 1, String.format(
                    "%d of %d click intervals %d ticks (%d at %d), none %d-%d ticks, %d judgements in a row",
                    window.histogram[shelf], INTERVALS, shelf, window.histogram[shelf - 1], shelf - 1, shelf + 1,
                    shelf + CLIFF_TICKS, run.length));
        }
    }

    /** The shortest gap of the window (ticks) that is a shelf with a cliff above it, or 0. */
    private int shelfTick(int[] histogram) {
        // Mean interval in ticks is sum / INTERVALS; c clicks per second is a mean of 20 / c ticks.
        if (window.sum * MIN_CPS > 20.0D * INTERVALS) {
            return 0;
        }
        int mode = 0;
        for (int k = 1; k <= ClickInterval.MAX_TICKS; k++) {
            mode = histogram[k] > histogram[mode] ? k : mode;
        }
        for (int g = Math.max(FIRST_TICK, mode + ABOVE_MODE); g <= LAST_TICK; g++) {
            int above = 0;
            for (int k = 1; k <= CLIFF_TICKS; k++) {
                above += histogram[g + k];
            }
            if (own[g] >= MIN_COUNT && histogram[g] >= RATIO * histogram[g - 1] && above == 0) {
                return g;
            }
        }
        return 0;
    }
}
