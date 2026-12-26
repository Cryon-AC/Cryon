package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Angles;

import java.util.Arrays;

/**
 * AimP: the yaw follows a move of the opponent that nobody could foresee within 100 ms of the first frame that shows
 * it. The position after client tick k is drawn before tick k + 1, so an aim assist turns after it in ticks k + 1 and k
 * + 2, and an aura that aims in the tick itself already in tick k; a hand needs 150-250 ms.
 *
 * <p>In fights every tick k gives a row: the yaw turn of ticks k + 1 and k + 2 (and, on its own, of tick k) against the
 * angle the opponent moved in tick k and all the player knew before it. The coefficient of that move is the answer to
 * what was new in it, and its t value how surely it is not zero. Who foresees a move (the rhythm of a strafe) turns
 * before it as much as after it, so the t value for the ticks just before is subtracted. Every {@value #WINDOW} rows
 * give two scores, each about normal for a hand; the sum of the last 1 to {@value #SCORES} over the square root of
 * their number fails above {@code margin}: a strong assist in one window, a weak one in a longer fight. See {@code
 * docs/checks/aim.md}. 18 KB from the first fight tick, four 14 x 14 solves per window.
 */
final class ReflexCheck {

    static final int COMBAT_TICKS = 20;
    static final int WINDOW = 400;
    /** Fewest rows judged when {@value #TICKS} fight ticks went by before the window was full. */
    static final int MIN_ROWS = 280;
    static final int TICKS = 1024;
    static final int SCORES = 12;
    /** Rows with a larger aim error, turn or move (degrees) are flicks and passes at arm's length: left out. */
    static final float MAX_ERROR = 30.0F;
    static final float MAX_TURN = 20.0F;
    static final float MAX_MOVE = 15.0F;
    /** Least squares of the opponent's moves left after what was foreseeable (degrees squared) for a window to tell. */
    static final double MIN_NEWS = 50.0D;
    /** A failure at {@value} times the limit is confirmed on its own (threshold 3.5, weight 2 at the limit). */
    private static final double FULL = 1.75D;

    /** Ticks a row reaches back and forth from its tick k. */
    private static final int BACK = 5;
    private static final int AHEAD = 2;
    /** The opponent's move, a constant, 3 turns, 4 earlier moves, 4 ticks of own walking, an older aim error. */
    private static final int TERMS = 14;
    /**
     * A hand that foresees a move turns most in tick k itself and half as surely in tick k - 1: what tick k - 1 shows
     * counts this many times against the turn of tick k. An aura turns in tick k alone.
     */
    private static final double FORESIGHT = 3.0D;
    /** The in-tick score is this much stricter: a hand's scatters less (at most 2.5 in 37 hours, the later one 3.9). */
    private static final double IN_TICK = 1.25D;
    private static final double MOST = 5.0D;
    private static final double SQRT_2 = Math.sqrt(2.0D);
    private static final double RIDGE = 1.0e-3D;

    private final SubCheck check;

    // Per fight tick: the yaw turn, the opponent's own angular move, the player's part of it, the aim error left, and
    // whether the opponent was in range and its position known exactly. Allocated on the first one.
    private float[] turn;
    private float[] move;
    private float[] own;
    private float[] error;
    private boolean[] near;
    private boolean[] exact;
    private short[] rows;
    private LeastSquares fit;
    private double[] unit;
    private int ticks;
    private int rowCount;
    /** Fight ticks in a row on one opponent ending now. */
    private int run;

    /** The scores of the last windows for the turn after the move's tick, and for the turn in it. */
    private final double[] after = new double[SCORES];
    private final double[] within = new double[SCORES];
    private int scoreCount;
    private int scoreNext;
    /**
     * Every judged window and the sum of their later scores, for the player's long-term profile: an assist too weak for
     * any fight lifts the mean over many. Written on the network thread, read by any.
     */
    private volatile long judgedWindows;
    private volatile double scoreSum;
    /** Of the last {@link #value}: degrees turned per degree the opponent moved. */
    private double coefficient;
    private double maxScore = Double.NEGATIVE_INFINITY;

    ReflexCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick t) {
        if (!check.settings().enabled || t.target == null || !t.fighting(COMBAT_TICKS)) {
            run = 0;
            return;
        }
        if (turn == null) {
            allocate();
        }
        if (!t.follows()) {
            run = 0;
        }
        int i = ticks++;
        if (run++ > 0) {
            // The opponent's move seen from where the player stood, then the player's own step.
            AimTick before = t.before();
            double seen = Angles.bearing(t.target.branchX(0) - before.x, t.target.branchZ(0) - before.z);
            turn[i] = (float) t.yawTurn;
            move[i] = (float) Angles.wrap(seen - before.bearing);
            own[i] = (float) Angles.wrap(t.bearing - seen);
        }
        error[i] = (float) Angles.wrap(t.bearing - t.yaw);
        near[i] = t.inRange();
        exact[i] = t.target.branchCount() == 1;
        // The run's first tick has no turn.
        if (run > BACK + AHEAD + 1 && usable(i - AHEAD)) {
            rows[rowCount++] = (short) (i - AHEAD);
        }
        if (rowCount == WINDOW || ticks == TICKS) {
            if (rowCount >= MIN_ROWS) {
                judge(t);
            }
            ticks = 0;
            rowCount = 0;
            run = 0;
        }
    }

    private void allocate() {
        turn = new float[TICKS];
        move = new float[TICKS];
        own = new float[TICKS];
        error = new float[TICKS];
        near = new boolean[TICKS];
        exact = new boolean[TICKS];
        rows = new short[WINDOW];
        fit = new LeastSquares(TERMS);
        unit = new double[TERMS];
    }

    private boolean usable(int k) {
        if (!near[k] || Math.abs(error[k]) > MAX_ERROR || Math.abs(move[k]) > MAX_MOVE) {
            return false;
        }
        for (int j = k - BACK; j <= k + AHEAD; j++) {
            if (Math.abs(turn[j]) > MAX_TURN) {
                return false;
            }
        }
        return exact[k - 2] && exact[k - 1] && exact[k] && exact[k + 1];
    }

    private void judge(AimTick t) {
        double foreseen = value(-1, 2);
        double late = value(1, 2);
        double lateCoefficient = coefficient;
        double early = FORESIGHT * Math.max(0.0D, value(-1, 1));
        // A turn that answers in tick k alone also shows in ticks k - 1 and k together, at 1 / sqrt(2) of its t value.
        double same = Math.min(value(0, 1), SQRT_2 * foreseen);
        if (Double.isNaN(late + foreseen + early + same)) {
            return;
        }
        check.judged++;
        after[scoreNext] = late - Math.max(0.0D, foreseen);
        remember(after[scoreNext]);
        within[scoreNext] = IN_TICK * (same - early);
        scoreNext = (scoreNext + 1) % SCORES;
        scoreCount = Math.min(SCORES, scoreCount + 1);
        double sumAfter = 0.0D;
        double sumWithin = 0.0D;
        double best = Double.NEGATIVE_INFINITY;
        int windows = 0;
        boolean inTick = false;
        for (int n = 1; n <= scoreCount; n++) {
            int at = (scoreNext - n + SCORES) % SCORES;
            sumAfter += after[at];
            sumWithin += within[at];
            double most = Math.max(sumAfter, sumWithin) / Math.sqrt(n);
            if (most > best) {
                best = most;
                windows = n;
                inTick = sumWithin > sumAfter;
            }
        }
        maxScore = Math.max(maxScore, best);
        double limit = check.settings().margin;
        if (best <= limit) {
            check.pass();
            return;
        }
        scoreCount = 0;
        check.failWeighted(t.player, 2.0D * Math.min(FULL, best / limit), best, String.format(
                "aim turned %.2f deg per deg the target had newly moved %s (score %.1f over %d x %d fight ticks, a"
                        + " hand: under 4)", inTick ? coefficient : lateCoefficient,
                inTick ? "in that same tick" : "within 100 ms of seeing it", best, windows, WINDOW));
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

    /**
     * The t value (its standard error robust to unequal noise) of the opponent's move in the row's tick k in the turn
     * of the {@code length} (1 or 2) ticks from k + {@code from} on, or NaN if there was nothing to react to.
     */
    private double value(int from, int length) {
        fit.clear(RIDGE);
        for (int n = 0; n < rowCount; n++) {
            fit.add(fill(rows[n], from, length));
        }
        if (!fit.factor(0.0D)) {
            return Double.NaN;
        }
        fit.solve(fit.right);
        Arrays.fill(unit, 0.0D);
        unit[0] = 1.0D;
        fit.solve(unit);
        // unit[0] is one over the squares of the move that the other terms do not explain.
        if (unit[0] * MIN_NEWS > 1.0D) {
            return Double.NaN;
        }
        double variance = 0.0D;
        for (int n = 0; n < rowCount; n++) {
            double residual = fill(rows[n], from, length);
            double weight = 0.0D;
            for (int r = 0; r < TERMS; r++) {
                residual -= fit.right[r] * fit.row[r];
                weight += unit[r] * fit.row[r];
            }
            variance += weight * weight * residual * residual;
        }
        coefficient = fit.right[0];
        variance *= (double) rowCount / (rowCount - TERMS);
        return variance > 0.0D ? coefficient / Math.sqrt(variance) : Double.NaN;
    }

    /** Fills the fit's row for tick {@code k} and returns the turn it is to explain. */
    private double fill(int k, int from, int length) {
        int at = k + from - 1;
        double[] row = fit.row;
        row[0] = move[k];
        row[1] = 1.0D;
        for (int n = 0; n < 3; n++) {
            row[2 + n] = turn[at - n];
        }
        for (int n = 0; n < 4; n++) {
            row[5 + n] = move[k - 1 - n];
            row[9 + n] = own[at - 1 + n];
        }
        row[13] = error[at - 3];
        return length == 1 ? turn[at + 1] : (double) turn[at + 1] + turn[at + 2];
    }

    /** The largest score of any judged window or run of windows (tests), or -Infinity. */
    double maxScore() {
        return maxScore;
    }
}
