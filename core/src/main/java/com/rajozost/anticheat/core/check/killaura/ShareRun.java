package com.rajozost.anticheat.core.check.killaura;

/**
 * A run of yaw turns that are each one share {@code k} of the angle left to a target ({@code turn = k * error}), the
 * model of smoothed aim used by AimH and KillAuraN. One least-squares k must explain every turn of the run within one
 * mouse step plus {@value AimHeuristics#PROP_SLACK} degree, with k between {@value AimHeuristics#PROP_MIN_SHARE} and
 * {@value AimHeuristics#PROP_MAX_SHARE}. Up to {@value AimHeuristics#PROP_MAX_IDLE} ticks in a row without a yaw turn
 * are skipped; a turn away from the target, a longer pause or an angle below {@value AimHeuristics#PROP_MIN_ERROR}
 * degrees ends the run. No allocation after construction.
 */
final class ShareRun {

    /** The tick was not judged (angle too small, turn away, or an idle tick). */
    static final int NONE = 0;
    /** The turn joined the run. */
    static final int ADDED = 1;
    /** No share explains the turn even on its own: evidence of a hand. */
    static final int PASS = 2;
    /** The run reached its full length; read {@link #share()} before {@link #clear()}. */
    static final int FULL = 3;

    private final double[] turns;
    private final double[] errors;
    private int count;
    private int idle;
    private double num;
    private double den;

    ShareRun(int length) {
        turns = new double[length];
        errors = new double[length];
    }

    /** Judges one tick: {@code turn} is this tick's yaw turn, {@code error} the angle left before it. */
    int feed(double turn, double error, double step) {
        if (Math.abs(error) < AimHeuristics.PROP_MIN_ERROR || turn * error < 0.0D) {
            count = 0;
            return NONE;
        }
        if (turn == 0.0D) {
            if (count > 0 && ++idle > AimHeuristics.PROP_MAX_IDLE) {
                count = 0;
            }
            return NONE;
        }
        idle = 0;
        if (!fits(turn, error, step)) {
            count = 0;
            if (!fits(turn, error, step)) {
                return PASS;
            }
        }
        return count == turns.length ? FULL : ADDED;
    }

    private boolean fits(double turn, double error, double step) {
        if (count == turns.length) {
            return false;
        }
        double n = (count == 0 ? 0.0D : num) + turn * error;
        double d = (count == 0 ? 0.0D : den) + error * error;
        double k = n / d;
        if (k < AimHeuristics.PROP_MIN_SHARE || k > AimHeuristics.PROP_MAX_SHARE) {
            return false;
        }
        double limit = step + AimHeuristics.PROP_SLACK;
        if (Math.abs(turn - k * error) > limit) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            if (Math.abs(turns[i] - k * errors[i]) > limit) {
                return false;
            }
        }
        turns[count] = turn;
        errors[count] = error;
        count++;
        num = n;
        den = d;
        return true;
    }

    /**
     * Whether the turns grew smaller as the angle closed, by more than twice what one may be off by. With a coarse mouse
     * step an even sweep fits a share as well, and so does following a player who runs ahead of the crosshair.
     */
    boolean slowsDown(double step) {
        return Math.abs(turns[0]) - Math.abs(turns[count - 1]) > 2.0D * (step + AimHeuristics.PROP_SLACK);
    }

    /** The run's least-squares share. */
    double share() {
        return num / den;
    }

    int count() {
        return count;
    }

    void clear() {
        count = 0;
        idle = 0;
    }
}
