package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * BacktrackF's comparison: the answers before a target's move that went away against those before one that came closer,
 * for each direction of the move before (the target's motion carries on). A t-test per direction, over a weighted window
 * of about {@value #WINDOW} pairs, with a variance over causes: all pairs that share their first one's burst or its move.
 * A failure empties the window, so the one that confirms it has pairs of its own. O(1) per pair, no allocation.
 */
final class WaitSides {

    static final int WINDOW = 600;
    static final double Z_LIMIT = 3.5D;
    static final double REPEAT_Z_LIMIT = 2.5D;
    static final double MIN_DIFF_MS = 12.0D;
    /** That much of it must show in the client's ticks: a slow frame delays an answer without one. */
    static final double MIN_SKIPPED_MS = 6.0D;
    static final int MIN_PAIRS = 30;
    /** Causes per side, where each weighs the same (Kish's effective sample size). */
    static final double MIN_CAUSES = 7.0D;
    /** Pairs before the first verdict: the weighted window must be about full. */
    static final int WARMUP_PAIRS = 400;
    static final int REPEAT_WARMUP_PAIRS = 300;
    private static final double LAMBDA = 1.0D - 1.0D / WINDOW;

    /** The pairs of one direction before and one next, weighted. */
    private static final class Side {
        double n;
        double sum;
        double skipped;
        /** Per closed cause the square of its deviations' sum, and of its count. */
        double causeSq;
        double sizeSq;
        double openN;
        double openSum;

        void decay() {
            n *= LAMBDA;
            sum *= LAMBDA;
            skipped *= LAMBDA;
            causeSq *= LAMBDA;
            sizeSq *= LAMBDA;
        }

        void add(double excess, double skippedMs) {
            n += 1.0D;
            sum += excess;
            skipped += skippedMs;
            openN += 1.0D;
            openSum += excess;
        }

        /** What the open cause's pairs stray from the mean together. */
        double strayed() {
            return openSum - openN * (sum / n);
        }

        void closeCause() {
            if (openN > 0.0D) {
                double d = strayed();
                causeSq += d * d;
                sizeSq += openN * openN;
                openN = 0.0D;
                openSum = 0.0D;
            }
        }

        /** Enough pairs, of enough causes of the same weight. */
        boolean known() {
            return n >= MIN_PAIRS && n * n / (sizeSq + openN * openN) >= MIN_CAUSES;
        }

        /** Variance of the mean, the open cause included as it stands. */
        double variance() {
            double d = strayed();
            return (causeSq + d * d) / (n * n);
        }

        void clear() {
            n = 0.0D;
            sum = 0.0D;
            skipped = 0.0D;
            causeSq = 0.0D;
            sizeSq = 0.0D;
            openN = 0.0D;
            openSum = 0.0D;
        }
    }

    private final SubCheck check;
    /** By the direction before and the next one: 0 farther, 1 closer. */
    private final Side[][] sides = {{new Side(), new Side()}, {new Side(), new Side()}};
    /** The open cause: its first pair's burst and move. */
    private long openBurst = -1L;
    private long openMove = -1L;
    private long pairs;
    /** {@link #pairs} when the window was last emptied. */
    private long windowStart;

    WaitSides(SubCheck check) {
        this.check = check;
    }

    long pairs() {
        return pairs;
    }

    void add(PlayerContext player, int before, int next, double excess, double skipped, long burst, long move) {
        boolean closes = burst != openBurst && move != openMove;
        if (closes) {
            openBurst = burst;
            openMove = move;
        }
        for (Side[] pair : sides) {
            for (Side side : pair) {
                if (closes) {
                    side.closeCause();
                }
                side.decay();
            }
        }
        sides[before][next].add(excess, skipped);
        pairs++;
        judge(player);
    }

    private void judge(PlayerContext player) {
        double tSum = 0.0D;
        double diffSum = 0.0D;
        double skippedDiff = 0.0D;
        int strata = 0;
        for (Side[] pair : sides) {
            Side farther = pair[0];
            Side closer = pair[1];
            if (farther.known() && closer.known()) {
                double diff = farther.sum / farther.n - closer.sum / closer.n;
                tSum += diff / Math.sqrt(farther.variance() + closer.variance() + 1.0D);
                diffSum += diff;
                skippedDiff += farther.skipped / farther.n - closer.skipped / closer.n;
                strata++;
            }
        }
        boolean repeat = windowStart > 0L && check.buffer() > 0.0D;
        if (strata == 0 || pairs - windowStart < (repeat ? REPEAT_WARMUP_PAIRS : WARMUP_PAIRS)) {
            return;
        }
        CheckSettings s = check.settings();
        double z = tSum / Math.sqrt(strata);
        double diff = diffSum / strata;
        if (z >= (repeat ? REPEAT_Z_LIMIT : Z_LIMIT) + s.margin && diff >= MIN_DIFF_MS
                && skippedDiff / strata >= MIN_SKIPPED_MS && s.enabled) {
            for (Side[] pair : sides) {
                pair[0].clear();
                pair[1].clear();
            }
            windowStart = pairs;
            check.fail(player, z, String.format(
                    "answers waited for the target's next move: %.0f ms later when it moved away next than when it"
                            + " came closer (t %.1f, %d pairs)", diff, z, pairs));
        } else {
            check.pass();
        }
    }
}
