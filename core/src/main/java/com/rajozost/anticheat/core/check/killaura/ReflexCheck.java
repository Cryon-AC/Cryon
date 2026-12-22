package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * AimP: the yaw follows a move of the target that nobody could foresee within 100 ms of the first frame that shows it.
 * The target's position after client tick k is drawn in the frames before tick k + 1, so an aim assist (alone or on top
 * of the player's own hand) turns after it in ticks k + 1 and k + 2; a hand needs 150-250 ms, so nothing it does in
 * those two ticks can depend on what was new in tick k.
 *
 * An aura that aims in the client tick itself, before its flying packet, answers the move of tick k already in tick k.
 *
 * <p>In fights (an attack within {@value #COMBAT_TICKS} ticks) every tick k whose neighbours are all known gives a row:
 * the yaw turn of ticks k + 1 and k + 2 (and, on its own, of tick k) against the angle the target itself moved in tick k
 * (seen from the player's previous position) and everything the player knew before it: the last three turns, the
 * target's four moves before, the player's own walking and an older aim error. The least-squares coefficient of the
 * target's move is then the answer to what was new in it, and its t value (standard error robust to unequal noise) is
 * how surely it is not zero. A player who foresees a move (the rhythm of a strafe, the knockback of an own hit) turns
 * before it as much as after it, so the same t value for the ticks just before (k - 1 and k for the later turn, k - 1,
 * {@value #FORESIGHT} times, for the turn of tick k) is subtracted if positive. A turn that answers in tick k alone also
 * shows in ticks k - 1 and k together, at 1 / sqrt(2) of its t value; one that does not is a chance.
 *
 * <p>Every {@value #WINDOW} rows give the two scores, each about normal for a hand (standard deviation 1.5: neighbouring
 * rows share a tick). The sum of a score's last 1 to {@value #SCORES} values over the square root of their number is
 * judged: above {@code margin} fails, so a strong assist fails in one window and a weak one in a longer fight. No
 * allocation per tick: 18 KB on the first fight tick, two atan2 per fight tick and four 14 x 14 solves per window.
 *
 * <p>The third sign of the same cheat, a yaw that tracks while the pitch never moves, is {@link FrozenPitchCheck}'s; it
 * fails into this check's buffer.
 */
final class ReflexCheck {

    static final int COMBAT_TICKS = 20;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;
    static final int WINDOW = 400;
    /** Fewest rows judged when {@value #TICKS} fight ticks went by before the window was full. */
    static final int MIN_ROWS = 280;
    static final int TICKS = 1024;
    static final int SCORES = 12;
    /** Rows with a larger aim error, turn or target move (degrees) are flicks and passes at arm's length: left out. */
    static final float MAX_ERROR = 30.0F;
    static final float MAX_TURN = 20.0F;
    static final float MAX_MOVE = 15.0F;
    /** Least squares of the target's moves left after what was foreseeable (degrees squared) for a window to tell. */
    static final double MIN_NEWS = 50.0D;
    /** A failure at {@value} times the limit is confirmed on its own (threshold 3.5, weight 2 at the limit). */
    private static final double FULL = 1.75D;

    /** Ticks a row reaches back and forth from its tick k. */
    private static final int BACK = 5;
    private static final int AHEAD = 2;
    /** The target's move, a constant, 3 turns, 4 earlier moves, 4 ticks of own walking, an older aim error. */
    private static final int TERMS = 14;
    /**
     * A hand that foresees the target turns most in tick k itself and half as surely in tick k - 1: what tick k - 1 shows
     * counts this many times against the turn of tick k. An aura turns in tick k alone.
     */
    private static final double FORESIGHT = 3.0D;
    /** The in-tick score is this much stricter: a hand's scatters less (at most 2.5 in 37 hours, 3.9 for the later one). */
    private static final double IN_TICK = 1.25D;
    private static final double SQRT_2 = Math.sqrt(2.0D);
    private static final double RIDGE = 1.0e-3D;

    private final SubCheck check = new SubCheck(CheckType.AIM_P);
    private final FrozenPitchCheck frozenPitch = new FrozenPitchCheck(check);

    /** Per fight tick: the yaw turn, the target's own angular move, the player's part of it, the aim error left. */
    private float[] turn;
    private float[] move;
    private float[] own;
    private float[] error;
    /** The target was in range, and its position was known exactly, at that tick. */
    private boolean[] near;
    private boolean[] exact;
    private short[] rows;
    private double[] matrix;
    private double[] fit;
    private double[] unit;
    private double[] row;
    private int ticks;
    private int rowCount;
    /** Consecutive fight ticks on one target ending now. */
    private int run;

    /** The scores of the last windows for the turn after the move's tick, and for the turn in it. */
    private final double[] after = new double[SCORES];
    private final double[] within = new double[SCORES];
    private int scoreCount;
    private int scoreNext;

    private int target = -1;
    private int sinceAttack = Integer.MAX_VALUE;
    private float lastYaw;
    private double lastX;
    private double lastZ;
    private double lastDirection;

    private double coefficient;
    private long judged;
    private double maxScore = Double.NEGATIVE_INFINITY;

    /**
     * Called once per tick-ending flying with the first player attacked in the tick, or -1. {@code gap}: the most ticks
     * beyond one since the last call ({@link PlayerContext#tickGap}); a call after a gap only starts a run. {@code step}: the mouse step
     * learnt from calm pitch changes, or 0.
     */
    void onTick(PlayerContext player, CheckSettings s, int attacked, boolean unknown, boolean forced, int gap,
                double step, ViolationSink sink) {
        frozenPitch.onTick(player, s, attacked, unknown, forced, gap, step, sink);
        if (attacked >= 0) {
            if (attacked != target) {
                target = attacked;
                run = 0;
            }
            sinceAttack = 0;
        } else if (sinceAttack < Integer.MAX_VALUE) {
            sinceAttack = (int) Math.min(Integer.MAX_VALUE, sinceAttack + 1L + gap);
        }
        if (!s.enabled || sinceAttack > COMBAT_TICKS || unknown || forced) {
            run = 0;
            return;
        }
        SelfState self = player.self();
        TrackedPlayer t = self.hasLook() && self.hasPosition() && !player.selfPossiblyRiding()
                ? player.entities().get(target) : null;
        if (t == null || t.branchCount() == 0 || t.degraded()) {
            run = 0;
            return;
        }
        if (turn == null) {
            allocate();
        }
        float yaw = self.yaw();
        double x = self.x();
        double z = self.z();
        double targetX = t.branchX(0);
        double targetZ = t.branchZ(0);
        double dx = targetX - x;
        double dz = targetZ - z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        double direction = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        if (gap > 0) {
            run = 0;
        }
        int i = ticks++;
        if (run++ > 0) {
            // The target's move seen from where the player stood, then the player's own step.
            double seen = Math.toDegrees(Math.atan2(targetZ - lastZ, targetX - lastX)) - 90.0D;
            turn[i] = (float) wrap((double) yaw - lastYaw);
            move[i] = (float) wrap(seen - lastDirection);
            own[i] = (float) wrap(direction - seen);
        }
        error[i] = (float) wrap(direction - yaw);
        near[i] = distance >= MIN_DISTANCE && distance <= MAX_DISTANCE;
        exact[i] = t.branchCount() == 1;
        lastYaw = yaw;
        lastX = x;
        lastZ = z;
        lastDirection = direction;
        // The run's first tick has no turn.
        if (run > BACK + AHEAD + 1 && usable(i - AHEAD)) {
            rows[rowCount++] = (short) (i - AHEAD);
        }
        if (rowCount == WINDOW || ticks == TICKS) {
            if (rowCount >= MIN_ROWS) {
                judge(player, s, sink);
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
        matrix = new double[TERMS * TERMS];
        fit = new double[TERMS];
        unit = new double[TERMS];
        row = new double[TERMS];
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

    private void judge(PlayerContext player, CheckSettings s, ViolationSink sink) {
        double foreseen = value(-1, 2);
        double late = value(1, 2);
        double lateCoefficient = coefficient;
        double early = FORESIGHT * Math.max(0.0D, value(-1, 1));
        double same = Math.min(value(0, 1), SQRT_2 * foreseen);
        if (Double.isNaN(late + foreseen + early + same)) {
            return;
        }
        judged++;
        after[scoreNext] = late - Math.max(0.0D, foreseen);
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
        if (best > s.margin) {
            scoreCount = 0;
            check.failWeighted(player, s, sink, 2.0D * Math.min(FULL, best / s.margin), best, String.format(
                    "aim turned %.2f deg per deg the target had newly moved %s (score %.1f over %d x %d fight ticks, a"
                            + " hand: under 4)", inTick ? coefficient : lateCoefficient,
                    inTick ? "in that same tick" : "within 100 ms of seeing it", best, windows, WINDOW));
        } else {
            check.pass(s);
        }
    }

    /**
     * The t value of the target's move in the row's tick k in the turn of the {@code length} (1 or 2) ticks from
     * k + {@code from} on, or NaN if the target gave nothing to react to.
     */
    private double value(int from, int length) {
        double[] a = matrix;
        for (int r = 0; r < TERMS; r++) {
            for (int c = 0; c <= r; c++) {
                a[r * TERMS + c] = r == c ? RIDGE : 0.0D;
            }
            fit[r] = 0.0D;
            unit[r] = r == 0 ? 1.0D : 0.0D;
        }
        for (int n = 0; n < rowCount; n++) {
            double y = fill(rows[n], from, length);
            for (int r = 0; r < TERMS; r++) {
                double v = row[r];
                fit[r] += v * y;
                for (int c = 0; c <= r; c++) {
                    a[r * TERMS + c] += v * row[c];
                }
            }
        }
        if (!factor()) {
            return Double.NaN;
        }
        solve(fit);
        solve(unit);
        // unit[0] is one over the squares of the move that the other terms do not explain.
        if (unit[0] * MIN_NEWS > 1.0D) {
            return Double.NaN;
        }
        double variance = 0.0D;
        for (int n = 0; n < rowCount; n++) {
            double residual = fill(rows[n], from, length);
            double weight = 0.0D;
            for (int r = 0; r < TERMS; r++) {
                residual -= fit[r] * row[r];
                weight += unit[r] * row[r];
            }
            variance += weight * weight * residual * residual;
        }
        coefficient = fit[0];
        variance *= (double) rowCount / (rowCount - TERMS);
        return variance > 0.0D ? fit[0] / Math.sqrt(variance) : Double.NaN;
    }

    /** Fills {@link #row} for tick {@code k} and returns the turn it is to explain. */
    private double fill(int k, int from, int length) {
        int at = k + from - 1;
        row[0] = move[k];
        row[1] = 1.0D;
        row[2] = turn[at];
        row[3] = turn[at - 1];
        row[4] = turn[at - 2];
        row[5] = move[k - 1];
        row[6] = move[k - 2];
        row[7] = move[k - 3];
        row[8] = move[k - 4];
        row[9] = own[at - 1];
        row[10] = own[at];
        row[11] = own[at + 1];
        row[12] = own[at + 2];
        row[13] = error[at - 3];
        return length == 1 ? turn[at + 1] : (double) turn[at + 1] + turn[at + 2];
    }

    /** Cholesky factor of {@link #matrix} in its lower half; false if it is not positive definite. */
    private boolean factor() {
        double[] a = matrix;
        for (int c = 0; c < TERMS; c++) {
            for (int r = c; r < TERMS; r++) {
                double v = a[r * TERMS + c];
                for (int k = 0; k < c; k++) {
                    v -= a[r * TERMS + k] * a[c * TERMS + k];
                }
                if (r == c) {
                    if (!(v > 0.0D)) {
                        return false;
                    }
                    a[r * TERMS + c] = Math.sqrt(v);
                } else {
                    a[r * TERMS + c] = v / a[c * TERMS + c];
                }
            }
        }
        return true;
    }

    private void solve(double[] b) {
        double[] a = matrix;
        for (int r = 0; r < TERMS; r++) {
            double v = b[r];
            for (int k = 0; k < r; k++) {
                v -= a[r * TERMS + k] * b[k];
            }
            b[r] = v / a[r * TERMS + r];
        }
        for (int r = TERMS - 1; r >= 0; r--) {
            double v = b[r];
            for (int k = r + 1; k < TERMS; k++) {
                v -= a[k * TERMS + r] * b[k];
            }
            b[r] = v / a[r * TERMS + r];
        }
    }

    private static double wrap(double degrees) {
        return degrees - 360.0D * Math.floor(degrees / 360.0D + 0.5D);
    }

    SubCheck check() {
        return check;
    }

    FrozenPitchCheck frozenPitch() {
        return frozenPitch;
    }

    /** Windows of {@value #WINDOW} fight ticks judged. */
    long judged() {
        return judged;
    }

    /** Largest score of any judged window or run of windows (research), or -Infinity. */
    double maxScore() {
        return maxScore;
    }
}
