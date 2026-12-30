package com.rajozost.anticheat.core.check.killaura;

import java.util.Arrays;

/**
 * How one axis of the player's aim answers what was new in the opponent's moves: a window of fight ticks, and a
 * regression of the turn some ticks after a move on that move and all the player knew before it. Memory from the first
 * tick on, O(1) per tick, one or two small solves per question; not thread-safe.
 */
final class ReflexFit {

    /** Least squares of the opponent's moves (degrees squared) per row left after what was foreseeable. */
    static final double MIN_NEWS = 0.125D;
    /** Ticks a row reaches back from its tick k. */
    private static final int BACK = 5;
    /** The opponent's move, a constant, 3 turns, 4 earlier moves, 4 ticks of own walking, an older aim error. */
    private static final int TERMS = 14;
    private static final double RIDGE = 1.0e-3D;

    private final int window;
    /** Ticks a row reaches past its tick k. */
    private final int ahead;
    /** The next tick's row reaches this many ticks back. */
    private final int unseen;
    /** Fight ticks after which a window that is not full is closed, and the fewest rows it is judged with then. */
    private final int most;
    private final int least;
    /** Rows with a larger aim error, turn or move (degrees) are left out. */
    private final float maxError;
    private final float maxTurn;
    private final float maxMove;

    // Per fight tick: the turn, the opponent's own angular move, the player's part of it, the aim error left, and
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
    /** Of the last {@link #value}: degrees turned per degree the opponent moved, and its standard error. */
    private double coefficient;
    private double deviation;

    /**
     * {@code window}: rows judged together; {@code ahead}: ticks after a move in which an answer is looked for; the
     * largest error, turn and move (degrees) a row may have.
     */
    ReflexFit(int window, int ahead, float maxError, float maxTurn, float maxMove) {
        this.window = window;
        this.ahead = ahead;
        unseen = BACK + ahead;
        this.maxError = maxError;
        this.maxTurn = maxTurn;
        this.maxMove = maxMove;
        most = window * 64 / 25;
        least = window * 7 / 10;
    }

    /** Whatever comes next does not follow the last tick. */
    void stop() {
        run = 0;
    }

    /** The next tick has no turn and no move: it is the first of a run. */
    boolean starts() {
        return run == 0;
    }

    /**
     * A fight tick (degrees): the turn in it, the opponent's move seen from where the player stood, what the player's
     * own step changed then, and the angle left to the opponent. True once a window is full.
     */
    boolean tick(double turned, double moved, double walked, double left, boolean inRange, boolean sure) {
        if (turn == null) {
            allocate();
        }
        if (ticks - unseen - kept() >= unseen) {
            compact(kept());
        }
        int i = ticks++;
        if (run++ > 0) {
            turn[i] = (float) turned;
            move[i] = (float) moved;
            own[i] = (float) walked;
        }
        error[i] = (float) left;
        near[i] = inRange;
        exact[i] = sure;
        // The run's first tick has no turn.
        if (run > unseen + 1 && usable(i - ahead)) {
            rows[rowCount++] = (short) (i - ahead);
        }
        return rowCount == window || ticks == most;
    }

    /** The first tick no row so far reaches. */
    private int kept() {
        return rowCount == 0 ? 0 : rows[rowCount - 1] + ahead + 1;
    }

    /** Drops the ticks from {@code to} on that no row reaches and none to come will: a window is rows, not time. */
    private void compact(int to) {
        int from = ticks - unseen;
        System.arraycopy(turn, from, turn, to, unseen);
        System.arraycopy(move, from, move, to, unseen);
        System.arraycopy(own, from, own, to, unseen);
        System.arraycopy(error, from, error, to, unseen);
        System.arraycopy(near, from, near, to, unseen);
        System.arraycopy(exact, from, exact, to, unseen);
        ticks = to + unseen;
    }

    /** Enough rows to judge a window that ran out of ticks. */
    boolean judgeable() {
        return rowCount >= least;
    }

    /** The next window. */
    void clear() {
        ticks = 0;
        rowCount = 0;
        run = 0;
    }

    private void allocate() {
        turn = new float[most];
        move = new float[most];
        own = new float[most];
        error = new float[most];
        near = new boolean[most];
        exact = new boolean[most];
        rows = new short[window];
        fit = new LeastSquares(TERMS);
        unit = new double[TERMS];
    }

    private boolean usable(int k) {
        if (!near[k] || Math.abs(error[k]) > maxError || Math.abs(move[k]) > maxMove) {
            return false;
        }
        for (int j = k - BACK; j <= k + ahead; j++) {
            if (Math.abs(turn[j]) > maxTurn) {
                return false;
            }
        }
        for (int j = k - 2; j < k + ahead; j++) {
            if (!exact[j]) {
                return false;
            }
        }
        return true;
    }

    /**
     * The t value (its standard error robust to unequal noise) of the opponent's move in the row's tick k in the turn
     * of the {@code length} ticks from k + {@code from} on, or NaN if there was nothing to react to.
     */
    double value(int from, int length) {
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
        if (unit[0] * MIN_NEWS * window > 1.0D) {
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
        deviation = Math.sqrt(variance);
        return variance > 0.0D ? coefficient / deviation : Double.NaN;
    }

    /** Degrees turned per degree of the move, of the last {@link #value}. */
    double coefficient() {
        return coefficient;
    }

    /** Its standard error. */
    double deviation() {
        return deviation;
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
        double turned = 0.0D;
        for (int n = 1; n <= length; n++) {
            turned += turn[at + n];
        }
        return turned;
    }
}
