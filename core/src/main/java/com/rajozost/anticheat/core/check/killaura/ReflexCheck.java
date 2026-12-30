package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Angles;

/**
 * AimP: the yaw follows a move of the opponent that nobody could foresee within 100 ms of the first frame that shows
 * it. The position after client tick k is drawn before tick k + 1, so an aim assist turns after it in ticks k + 1 and k
 * + 2, and an aura that aims in the tick itself already in tick k; a hand needs 150-250 ms.
 *
 * <p>In fights every tick k gives a row: the yaw turn of ticks k + 1 and k + 2 (and, on its own, of tick k) against the
 * angle the opponent moved in tick k and all the player knew before it. The coefficient of that move is the answer to
 * what was new in it, and its t value how surely it is not zero. Who foresees a move (the rhythm of a strafe) turns
 * before it as much as after it, so the t value for the ticks just before is subtracted. Every {@value #WINDOW} rows
 * give two scores, each about normal for a hand; the sum of the last 1 to {@value RunningScore#KEPT} over the square root of
 * their number fails above {@code margin}: a strong assist in one window, a weak one in a longer fight. See {@code
 * docs/checks/aim.md}. 18 KB from the first fight tick, four 14 x 14 solves per window.
 */
final class ReflexCheck {

    static final int COMBAT_TICKS = 20;
    static final int WINDOW = 400;
    /** A larger aim error, turn or move (degrees) is a flick or a pass at arm's length. */
    static final float MAX_ERROR = 30.0F;
    static final float MAX_TURN = 20.0F;
    static final float MAX_MOVE = 15.0F;
    /** A failure at {@value} times the limit is confirmed on its own (threshold 3.5, weight 2 at the limit). */
    static final double FULL = 1.75D;

    /**
     * A hand that foresees a move turns most in tick k itself and half as surely in tick k - 1: what tick k - 1 shows
     * counts this many times against the turn of tick k. An aura turns in tick k alone.
     */
    private static final double FORESIGHT = 3.0D;
    /** The in-tick score is this much stricter: a hand's scatters less (at most 2.5 in 37 hours, the later one 3.9). */
    private static final double IN_TICK = 1.25D;
    private static final double MOST = 5.0D;
    private static final double SQRT_2 = Math.sqrt(2.0D);

    private final SubCheck check;

    private final ReflexFit fit = new ReflexFit(WINDOW, MAX_ERROR, MAX_TURN, MAX_MOVE);

    /** For the turn after the move's tick, and for the turn in it. */
    private final RunningScore after = new RunningScore();
    private final RunningScore within = new RunningScore();
    /**
     * Every judged window and the sum of their later scores, for the player's long-term profile: an assist too weak for
     * any fight lifts the mean over many. Written on the network thread, read by any.
     */
    private volatile long judgedWindows;
    private volatile double scoreSum;
    private double maxScore = Double.NEGATIVE_INFINITY;

    ReflexCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick t) {
        if (!check.settings().enabled || t.target == null || !t.fighting(COMBAT_TICKS)) {
            fit.stop();
            return;
        }
        if (!t.follows()) {
            fit.stop();
        }
        double turned = 0.0D;
        double moved = 0.0D;
        double walked = 0.0D;
        if (!fit.starts()) {
            // The opponent's move seen from where the player stood, then the player's own step.
            AimTick before = t.before();
            double seen = Angles.bearing(t.target.branchX(0) - before.x, t.target.branchZ(0) - before.z);
            turned = t.yawTurn;
            moved = Angles.wrap(seen - before.bearing);
            walked = Angles.wrap(t.bearing - seen);
        }
        if (fit.tick(turned, moved, walked, Angles.wrap(t.bearing - t.yaw), t.inRange(),
                t.target.branchCount() == 1)) {
            if (fit.judgeable()) {
                judge(t);
            }
            fit.clear();
        }
    }

    private void judge(AimTick t) {
        double foreseen = fit.value(-1, 2);
        double late = fit.value(1, 2);
        double lateCoefficient = fit.coefficient();
        double early = FORESIGHT * Math.max(0.0D, fit.value(-1, 1));
        // A turn that answers in tick k alone also shows in ticks k - 1 and k together, at 1 / sqrt(2) of its t value.
        double same = Math.min(fit.value(0, 1), SQRT_2 * foreseen);
        if (Double.isNaN(late + foreseen + early + same)) {
            return;
        }
        check.judged++;
        double score = late - Math.max(0.0D, foreseen);
        remember(score);
        after.add(score);
        within.add(IN_TICK * (same - early));
        boolean inTick = within.best() > after.best();
        RunningScore most = inTick ? within : after;
        double best = most.best();
        maxScore = Math.max(maxScore, best);
        double limit = check.settings().margin;
        if (best <= limit) {
            check.pass();
            return;
        }
        after.clear();
        within.clear();
        check.failWeighted(t.player, 2.0D * Math.min(FULL, best / limit), best, String.format(
                "aim turned %.2f deg per deg the target had newly moved %s (score %.1f over %d x %d fight ticks, a"
                        + " hand: under 4)", inTick ? fit.coefficient() : lateCoefficient,
                inTick ? "in that same tick" : "within 100 ms of seeing it", best, most.windows(), WINDOW));
    }

    /** One window counts at most {@value #MOST}: a mean over hours must not come from a few of them. */
    private void remember(double score) {
        scoreSum += Math.max(-MOST, Math.min(MOST, score));
        judgedWindows++;
    }

    long judgedWindows() {
        return judgedWindows;
    }

    double scoreSum() {
        return scoreSum;
    }

    /** The largest score of any judged window or run of windows (tests), or -Infinity. */
    double maxScore() {
        return maxScore;
    }
}
