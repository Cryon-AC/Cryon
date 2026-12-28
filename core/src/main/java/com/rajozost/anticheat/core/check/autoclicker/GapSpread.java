package com.rajozost.anticheat.core.check.autoclicker;

/**
 * How much the last click gaps vary when they are added up, which tells a program from two fingers that take turns
 * (butterfly clicking). A program draws one delay after another, so two gaps in a row vary by a whole delay more than one
 * does, or it keeps a schedule, so eight in a row always last as long. Two fingers share a beat: what makes one gap long
 * makes the next one short, and the beat wanders, so two gaps vary hardly more than one and eight a lot. The rounding to
 * ticks adds the same to all of them. O(1) per gap, O(gaps) per question; no allocation.
 */
final class GapSpread {

    /** The most gaps a question looks back on. */
    private static final int KEPT = 512;
    /** Set for a gap that does not come right after the one before it. */
    private static final int APART = 32;

    /** Drawn: the least that a second gap adds, as a share of what one varies by. Two fingers add 0.0-0.3 of it. */
    private static final double SHARE = 0.5D;
    /** Drawn over two ticks or more: the least variance (ticks squared) that a second gap adds. */
    private static final double WIDE = 0.1D;
    /** What a hand may show above that by luck, over the number of gaps: 0.13 in 150 of them, 0.05 in 400. */
    private static final double LUCK = 20.0D;
    /** On a schedule: the most that this many gaps in a row vary. Two fingers 0.35 or more, one finger 0.33. */
    private static final int ROW = 8;
    private static final double SCHEDULE = 0.27D;
    /** A gap this long (ticks) is no slow click but a pause. */
    private static final int LET_GO = 6;
    /** Slow gaps in pairs: at least this many, and this share of what chance makes. Two fingers make 0.1-0.3 of it. */
    private static final int PAIRS = 3;
    private static final double PAIR_SHARE = 0.5D;

    private final byte[] gaps = new byte[KEPT];
    private long count;
    private boolean apart = true;

    /** The next gap does not come right after the last one: a pause, or a gap of unknown length, lies between. */
    void onPause() {
        apart = true;
    }

    void add(int gap) {
        gaps[(int) (count++ % KEPT)] = (byte) (apart ? gap | APART : gap);
        apart = false;
    }

    /** The last {@code n} gaps were drawn one by one. */
    boolean drawn(int n) {
        double one = variance(n, 1);
        return variance(n, 2) - one >= SHARE * one;
    }

    /** They were, and from delays that lie ticks apart. */
    boolean drawnWide(int n) {
        return variance(n, 2) - variance(n, 1) >= WIDE + LUCK / n && drawn(n);
    }

    /** The last {@code n} gaps keep a schedule. */
    boolean scheduled(int n) {
        return variance(n, ROW) <= SCHEDULE;
    }

    /** The last {@code n} gaps were all one tick, but for those so long that the button was let go. */
    boolean onlyOnes(int n) {
        int ones = 0;
        for (long k = count - 1; ones < n && k >= Math.max(0L, count - KEPT); k--) {
            int gap = at(k) & APART - 1;
            if (gap != 1 && gap < LET_GO) {
                return false;
            }
            ones += gap == 1 ? 1 : 0;
        }
        return ones == n;
    }

    /** The last {@code n} gaps hold more than a click a tick (20 clicks/s): two fingers in turns are slower. */
    boolean fasterThanTicks(int n) {
        int asked = Math.min(n, KEPT);
        int sum = 0;
        for (long k = Math.max(0L, count - asked); k < count; k++) {
            sum += at(k) & APART - 1;
        }
        return count >= asked && sum < asked;
    }

    /**
     * Near a click in every tick, gaps of two ticks follow each other as often as chance has it among the last {@code n}:
     * each click was drawn on its own. A beat that needs one every so often never needs two in a row.
     */
    boolean slowInPairs(int n) {
        int ones = 0;
        int twos = 0;
        int neighbours = 0;
        int pairs = 0;
        int before = 0;
        for (long k = count - Math.min(n, count); k < count; k++) {
            int gap = at(k);
            before = gap >= APART ? 0 : before;
            gap &= APART - 1;
            ones += gap == 1 ? 1 : 0;
            twos += gap == 2 ? 1 : 0;
            if (gap == 1 || gap == 2) {
                neighbours += before > 0 ? 1 : 0;
                pairs += before == 2 && gap == 2 ? 1 : 0;
                before = gap;
            } else {
                before = 0;
            }
        }
        double share = (double) twos / Math.max(1, ones + twos);
        return pairs >= PAIRS && pairs >= PAIR_SHARE * neighbours * share * share;
    }

    private int at(long gap) {
        return gaps[(int) (gap % KEPT)];
    }

    /** The variance (ticks squared) of {@code row} gaps in a row, added up, over the last {@code n}. */
    private double variance(int n, int row) {
        int inRow = 0;
        int rowSum = 0;
        int rows = 0;
        long sum = 0L;
        long squares = 0L;
        for (long k = count - Math.min(Math.min(n, KEPT), count); k < count; k++) {
            int gap = at(k);
            if (gap >= APART) {
                inRow = 0;
                rowSum = 0;
            }
            rowSum += gap & APART - 1;
            if (++inRow > row) {
                rowSum -= at(k - row) & APART - 1;
            }
            if (inRow >= row) {
                rows++;
                sum += rowSum;
                squares += (long) rowSum * rowSum;
            }
        }
        double mean = (double) sum / rows;
        return (double) squares / rows - mean * mean;
    }
}
