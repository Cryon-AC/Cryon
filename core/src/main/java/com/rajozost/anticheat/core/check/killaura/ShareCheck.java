package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;

/**
 * AimH, first rule: {@value #RUN} yaw turns in a row are one share {@code k} of the angle left to the opponent, each
 * within one mouse step: smoothing that closes k % of the angle every tick, also on a moving target. One least-squares k
 * must explain them all. See {@code docs/checks/aim.md}.
 */
final class ShareCheck {

    static final int COMBAT_TICKS = 20;
    /** Legit traces have at most 3 in a row (all 199 traces at most 4). */
    static final int RUN = 5;
    /**
     * Ticks in a row without a yaw turn that a run skips: a slow smoothing turns every second tick, or rounds a share
     * below half a mouse step to 0.
     */
    static final int MAX_IDLE = 2;
    static final double MIN_ERROR = 5.0D;
    static final double MIN_SHARE = 0.05D;
    static final double MAX_SHARE = 0.95D;
    /** Residual allowed per turn on top of one mouse step. */
    static final double SLACK = 0.01D;
    /**
     * Up to this mouse step (about 102 % sensitivity) a run weighs 2, above it 2 x (this / step)^2: each turn may be one
     * step off, so with coarse steps a hand's turns fit a share by chance.
     */
    static final double FULL_STEP = 0.155D;

    private final SubCheck check;
    /** The tick before was in a fight, with the angle to the opponent known. */
    private boolean known;

    // The run: its turns, the angles left before each, and the sums of its least-squares share.
    private final double[] turns = new double[RUN];
    private final double[] errors = new double[RUN];
    private int count;
    private int idle;
    private double num;
    private double den;

    ShareCheck(SubCheck check) {
        this.check = check;
    }

    /** {@code step}: the mouse step, or 0 while unknown. */
    void onTick(AimTick t, double step) {
        boolean first = !known;
        known = t.turned() && t.inRange() && t.fighting(COMBAT_TICKS);
        if (!known || first || !t.follows() || step <= 0.0D) {
            clear();
            return;
        }
        double turn = t.yawTurn;
        double error = t.before().offset;
        if (Math.abs(error) < MIN_ERROR || turn * error < 0.0D) {
            count = 0;
            return;
        }
        if (turn == 0.0D) {
            if (count > 0 && ++idle > MAX_IDLE) {
                count = 0;
            }
            return;
        }
        idle = 0;
        if (!joins(turn, error, step)) {
            // The run starts over with this turn alone, if a share explains it.
            count = 0;
            joins(turn, error, step);
        }
        check.judged++;
        if (count < RUN) {
            check.pass();
            return;
        }
        double fine = Math.min(1.0D, FULL_STEP / step);
        check.failWeighted(t.player, 2.0D * fine * fine, 1.0D, String.format(
                "%d yaw turns in a row were %.3f of the angle left to #%d (last: %.2f of %.2f deg, step %.4f)",
                RUN, num / den, t.opponent, turn, error, step));
        clear();
    }

    /** Adds the turn if one share explains it and every turn of the run. */
    private boolean joins(double turn, double error, double step) {
        double n = (count == 0 ? 0.0D : num) + turn * error;
        double d = (count == 0 ? 0.0D : den) + error * error;
        double k = n / d;
        double limit = step + SLACK;
        if (k < MIN_SHARE || k > MAX_SHARE || Math.abs(turn - k * error) > limit) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            if (Math.abs(turns[i] - k * errors[i]) > limit) {
                return false;
            }
        }
        turns[count] = turn;
        errors[count++] = error;
        num = n;
        den = d;
        return true;
    }

    private void clear() {
        count = 0;
        idle = 0;
    }
}
