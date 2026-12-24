package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

/**
 * BacktrackA's sign that needs no calm play and no fast line: hold after hold in a fight starts at its full delay, stays
 * there answer after answer, and is as long as the one before.
 *
 * <p>A lost segment or a Wi-Fi stall lets everything it held go at once, so each answer behind it is less late than the one
 * before; a queue that fills up makes each a little later, and a route whose delay drifts crosses the limit bit by bit.
 * Only a delay that is switched on and off is level from its first answer, and a step up and down. O(1) per answer, no
 * allocation.
 */
final class LevelHolds {

    /** Holds in a row, all level and alike; legit recordings reach 2. */
    static final int ROW = 6;
    /** A hold is level while its answers, from the first, differ by this at most: the line's jitter and a frame. */
    static final long LEVEL_NANOS = 50L * MS;
    static final long MIN_LEVEL_NANOS = 200L * MS;
    /** The answers right before and after a hold are this much, and more than its own spread, below its lowest. */
    static final long STEP_NANOS = 30L * MS;
    /** Most the middles of the row's levels differ. */
    static final long ALIKE_NANOS = 30L * MS;
    /** A longer time between two holds ends the row. */
    static final long MAX_BETWEEN_NANOS = FightHolds.WINDOW_SECONDS * LagLine.SECOND;

    /** How late the last answer on time was. */
    private long onTime = Long.MAX_VALUE / 2;
    private boolean holding;
    private boolean combat;
    private long first;
    private long last;
    private boolean level;
    private long levelEnd;
    private long least;
    private long most;

    private int row;
    private long rowEnd;
    /** Twice the lowest and the highest middle of the row. */
    private long lowest;
    private long highest;

    /** An answer {@code excess} above the floor is held; {@code inCombat}: a hold that starts with it starts in a fight. */
    void held(long nanos, long excess, boolean inCombat) {
        if (!holding) {
            holding = true;
            combat = inCombat;
            first = nanos;
            level = true;
            least = excess;
            most = excess;
        }
        last = nanos;
        if (level) {
            long low = Math.min(least, excess);
            long high = Math.max(most, excess);
            level = high - low <= LEVEL_NANOS;
            if (level) {
                least = low;
                most = high;
                levelEnd = nanos;
            }
        }
    }

    boolean holding() {
        return holding;
    }

    /** An answer on time, {@code excess} late: the hold is over. Whether it completes or continues a row of {@value #ROW}. */
    boolean ended(long excess) {
        long around = Math.max(onTime, excess);
        onTime = excess;
        if (!holding) {
            return false;
        }
        holding = false;
        if (row > 0 && first - rowEnd > MAX_BETWEEN_NANOS) {
            row = 0;
        }
        rowEnd = last;
        if (!combat || levelEnd - first < MIN_LEVEL_NANOS
                || least - around < Math.max(STEP_NANOS, most - least)) {
            row = 0;
            return false;
        }
        long middle = least + most;
        long low = row == 0 ? middle : Math.min(lowest, middle);
        long high = row == 0 ? middle : Math.max(highest, middle);
        if (high - low > 2 * ALIKE_NANOS) {
            row = 0;
            low = middle;
            high = middle;
        }
        lowest = low;
        highest = high;
        row++;
        return row >= ROW;
    }

    int row() {
        return row;
    }

    /** How late the last hold's answers were, in the middle. */
    long middle() {
        return (least + most) / 2;
    }
}
