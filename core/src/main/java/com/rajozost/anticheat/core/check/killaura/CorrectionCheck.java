package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Angles;

/**
 * AimM: in fights each tick's yaw turn closes a share of the angle left to the opponent, with none of a hand's
 * momentum. A smoothing aim assist plans every tick's turn from the error alone; a hand carries on from its last turn
 * and corrects slowly. Every tick between two attacks joins a least-squares fit of the turn on the error the tick
 * before, the opponent's angular motion and the turn before. After {@value #WINDOW} of them the error's coefficient
 * (the share) minus the last turn's (the momentum) is judged against {@code margin}: legit at most -0.20, the simulated
 * hand at most 0.05, smoothing assists 0.2-0.95. See {@code docs/checks/aim.md}. One 6 x 6 solve per window.
 */
final class CorrectionCheck {

    static final int WINDOW = 300;
    /** An attack came at most this many ticks before the tick, and another at most this many after it. */
    static final int BEFORE = 10;
    static final int AFTER = 10;
    /** Largest error (degrees) that joins the fit; flicks onto the opponent are left out. */
    static final double MAX_ERROR = 10.0D;
    /** The terms: error, the opponent's motion before, in and after the last tick, the last turn, a constant. */
    private static final int TERMS = 6;
    /** The least pivot, against the largest square: below it the terms cannot be told apart. */
    private static final double SINGULAR = 1.0e-10D;

    private final SubCheck check;
    private final LeastSquares fit = new LeastSquares(TERMS);
    private int rows;
    /** Ticks in a row between attacks on one opponent, each turned but the first, ending at the last judged. */
    private int run;
    private double maxScore = Double.NEGATIVE_INFINITY;

    CorrectionCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick t) {
        CheckSettings s = check.settings();
        if (!s.enabled) {
            run = 0;
            return;
        }
        // The tick AFTER ticks ago: whether an attack followed it is known now.
        AimTick j = t.back(AFTER);
        long since = t.lastAttack - j.clock;
        if (!j.inRange() || !j.fighting(BEFORE) || since < 0L || since > AFTER) {
            run = 0;
            return;
        }
        AimTick c = j.before();
        // A tick without a turn (no frame before it at low fps or in a stutter, or a still hand) only starts a run: the
        // turns into the last three ticks of a row must all be there.
        if (run == 0 || !j.follows() || j.yaw == c.yaw && j.pitch == c.pitch) {
            run = 1;
            return;
        }
        if (++run >= 4 && Math.abs(c.offset) <= MAX_ERROR) {
            add(j, c);
            if (++rows >= WINDOW) {
                judge(t, s.margin);
            }
        }
    }

    private void add(AimTick j, AimTick c) {
        AimTick b = c.before();
        fit.row[0] = c.offset;
        fit.row[1] = Angles.wrap(b.bearing - b.before().bearing);
        fit.row[2] = Angles.wrap(c.bearing - b.bearing);
        fit.row[3] = Angles.wrap(j.bearing - c.bearing);
        fit.row[4] = c.yawTurn;
        fit.row[5] = 1.0D;
        fit.add(j.yawTurn);
    }

    private void judge(AimTick t, double margin) {
        boolean solved = fit.factor(SINGULAR);
        if (solved) {
            fit.solve(fit.right);
        }
        double share = fit.right[0];
        double momentum = fit.right[4];
        double score = share - momentum;
        fit.clear(0.0D);
        rows = 0;
        if (!solved || score != score) {
            return;
        }
        check.judged++;
        maxScore = Math.max(maxScore, score);
        if (score > margin) {
            check.fail(t.player, 1.0D, String.format(
                    "aim closed %.2f of the angle left each tick with momentum %.2f (%.2f, legit up to -0.20) over %d"
                            + " fight ticks", share, momentum, score, WINDOW));
        } else {
            check.pass();
        }
    }

    /** The largest share minus momentum of any judged window (tests), or -Infinity. */
    double maxScore() {
        return maxScore;
    }
}
