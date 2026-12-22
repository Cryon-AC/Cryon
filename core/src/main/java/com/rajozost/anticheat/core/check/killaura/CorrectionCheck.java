package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * AimM: in fights each tick's yaw turn closes a share of the angle left to the target, with none of a hand's momentum.
 * A smoothing aim assist plans every tick's turn from the error to the target (a share of it plus noise) and plays it
 * out over the frames of the next tick: bit-exact mouse turns, but the turn depends on the error alone. A hand carries
 * on from its last turn (the arm's inertia) and corrects slowly. Between attacks (one at most {@value #BEFORE} ticks
 * before and one at most {@value #AFTER} after; ticks are judged {@value #AFTER} ticks late for that), with the last
 * attacked player {@value #MIN_DISTANCE}-{@value #MAX_DISTANCE} blocks away and tracked exactly, every tick whose
 * previous tick was at most {@value #MAX_ERROR} degrees off the player's centre joins a least-squares fit of the yaw
 * turn on the error left at the previous tick, the target's angular motion of the tick before, of that tick and of the
 * tick itself, the previous turn and a constant. The turns into the tick and the two before it must all be there: a
 * tick without a turn (no frame before it at low FPS or in a stutter, or a still hand) only starts a new run. Every
 * {@value #WINDOW} such ticks the error's coefficient (the share the turn closes) minus the previous turn's
 * (momentum) is judged: above {@code margin} fails. Measured 2026-12-20: legit at most -0.20, the simulated hand at
 * 8-400 FPS at most 0.05, smoothing assists 0.2-0.95. A server rotation, riding, spectator, an untracked target or a
 * target change breaks the run; the fit keeps its sums. No allocation after construction; one 6x6 solve per window.
 */
final class CorrectionCheck {

    static final int WINDOW = 300;
    static final int BEFORE = 10;
    static final int AFTER = 10;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;
    /** Largest error (degrees) at the previous tick that joins the fit; flicks onto the target are left out. */
    static final double MAX_ERROR = 10.0D;
    /** Terms: error, target motion before / of / after the previous tick, previous turn, constant. */
    private static final int TERMS = 6;
    /** Ticks kept: the {@value #AFTER} still waiting for an attack and the four of a fit row. */
    private static final int RING = 16;

    private final SubCheck check = new SubCheck(CheckType.AIM_M);
    private final float[] yaw = new float[RING];
    private final double[] direction = new double[RING];
    private final boolean[] usable = new boolean[RING];
    /** The look changed since the tick before: a frame was rendered between them. */
    private final boolean[] turned = new boolean[RING];
    private float lastYaw;
    private float lastPitch;
    private final int[] targets = new int[RING];
    /** {@link #clock} at each tick. */
    private final long[] clocks = new long[RING];
    private long ticks;
    /** The most ticks so far: one per call plus its gap; {@code sinceAttack} counts the same way. */
    private long clock;
    /** Consecutive ticks between attacks on one target, each turned but the first, ending at the last judged. */
    private int run;

    private final double[] xtx = new double[TERMS * TERMS];
    private final double[] xty = new double[TERMS];
    private final double[] row = new double[TERMS];
    private final double[] solve = new double[TERMS * (TERMS + 1)];
    private final double[] beta = new double[TERMS];
    private int rows;

    private int target = -1;
    private int sinceAttack = Integer.MAX_VALUE;
    private long judged;
    private double maxScore = Double.NEGATIVE_INFINITY;

    /**
     * Called once per tick-ending flying with the first player attacked in the tick, or -1. {@code gap}: the most ticks
     * beyond one since the last call ({@link PlayerContext#tickGap}); the attack windows count the most ticks, and a
     * call after a gap only starts a run (the ticks of a row must follow each other).
     */
    void onTick(PlayerContext player, CheckSettings s, int attacked, boolean unknown, boolean forced, int gap,
                ViolationSink sink) {
        clock += 1L + gap;
        if (attacked >= 0) {
            target = attacked;
            sinceAttack = 0;
        } else if (sinceAttack < Integer.MAX_VALUE) {
            sinceAttack = (int) Math.min(Integer.MAX_VALUE, sinceAttack + 1L + gap);
        }
        if (!s.enabled) {
            if (ticks != 0) {
                ticks = 0;
                run = 0;
                reset();
            }
            return;
        }
        SelfState self = player.self();
        int i = (int) (ticks % RING);
        boolean ok = target >= 0 && sinceAttack <= BEFORE && !unknown && !forced && self.hasLook()
                && self.hasPosition() && !player.selfPossiblyRiding();
        double dir = 0.0D;
        if (ok) {
            TrackedPlayer t = player.entities().get(target);
            ok = t != null && t.branchCount() > 0 && !t.degraded();
            if (ok) {
                double dx = t.branchX(0) - self.x();
                double dz = t.branchZ(0) - self.z();
                double distance = Math.sqrt(dx * dx + dz * dz);
                ok = distance >= MIN_DISTANCE && distance <= MAX_DISTANCE;
                dir = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
            }
        }
        float yawNow = self.yaw();
        float pitchNow = self.pitch();
        yaw[i] = yawNow;
        direction[i] = dir;
        usable[i] = ok;
        turned[i] = (yawNow != lastYaw || pitchNow != lastPitch) && gap == 0;
        lastYaw = yawNow;
        lastPitch = pitchNow;
        targets[i] = target;
        clocks[i] = clock;
        ticks++;
        if (ticks > AFTER) {
            // The tick AFTER ticks ago: an attack since then (sinceAttack <= AFTER) puts it between attacks.
            judgeTick(player, s, sink, (int) ((ticks - 1 - AFTER) % RING));
        }
    }

    private void judgeTick(PlayerContext player, CheckSettings s, ViolationSink sink, int j) {
        // The last attack came at or after tick j, at most AFTER ticks after it.
        long span = clock - clocks[j];
        if (!usable[j] || sinceAttack > span || span - sinceAttack > AFTER) {
            run = 0;
            return;
        }
        int c = (j + RING - 1) % RING;
        if (run == 0 || !turned[j] || targets[j] != targets[c]) {
            // A tick without a turn (no frame before it at low FPS or in a stutter, or a still hand) only starts a
            // run: the turns into the last three ticks of a row must all be there.
            run = 1;
            return;
        }
        if (++run < 4) {
            return;
        }
        int b = (j + RING - 2) % RING;
        int a = (j + RING - 3) % RING;
        double error = wrap(direction[c] - yaw[c]);
        if (Math.abs(error) > MAX_ERROR) {
            return;
        }
        row[0] = error;
        row[1] = wrap(direction[b] - direction[a]);
        row[2] = wrap(direction[c] - direction[b]);
        row[3] = wrap(direction[j] - direction[c]);
        row[4] = wrap((double) yaw[c] - yaw[b]);
        row[5] = 1.0D;
        double turn = wrap((double) yaw[j] - yaw[c]);
        for (int r = 0; r < TERMS; r++) {
            double v = row[r];
            xty[r] += v * turn;
            for (int k = r; k < TERMS; k++) {
                xtx[r * TERMS + k] += v * row[k];
            }
        }
        if (++rows >= WINDOW) {
            judge(player, s, sink);
        }
    }

    private void judge(PlayerContext player, CheckSettings s, ViolationSink sink) {
        boolean solved = fit();
        reset();
        if (!solved) {
            return;
        }
        judged++;
        double share = beta[0];
        double momentum = beta[4];
        double score = share - momentum;
        maxScore = Math.max(maxScore, score);
        if (score > s.margin) {
            check.fail(player, s, sink, 1.0D, String.format(
                    "aim closed %.2f of the angle left each tick with momentum %.2f (%.2f, legit up to -0.20) over %d"
                            + " fight ticks", share, momentum, score, WINDOW));
        } else {
            check.pass(s);
        }
    }

    /** Solves the normal equations into {@link #beta} (Gaussian elimination, partial pivoting); false if singular. */
    private boolean fit() {
        int w = TERMS + 1;
        double scale = 0.0D;
        for (int r = 0; r < TERMS; r++) {
            scale = Math.max(scale, xtx[r * TERMS + r]);
            for (int k = 0; k < TERMS; k++) {
                solve[r * w + k] = r <= k ? xtx[r * TERMS + k] : xtx[k * TERMS + r];
            }
            solve[r * w + TERMS] = xty[r];
        }
        for (int col = 0; col < TERMS; col++) {
            int pivot = col;
            for (int r = col + 1; r < TERMS; r++) {
                if (Math.abs(solve[r * w + col]) > Math.abs(solve[pivot * w + col])) {
                    pivot = r;
                }
            }
            double p = solve[pivot * w + col];
            if (!(Math.abs(p) > 1e-10 * scale)) {
                return false;
            }
            if (pivot != col) {
                for (int k = col; k < w; k++) {
                    double t = solve[col * w + k];
                    solve[col * w + k] = solve[pivot * w + k];
                    solve[pivot * w + k] = t;
                }
            }
            for (int r = col + 1; r < TERMS; r++) {
                double f = solve[r * w + col] / p;
                if (f != 0.0D) {
                    for (int k = col; k < w; k++) {
                        solve[r * w + k] -= f * solve[col * w + k];
                    }
                }
            }
        }
        for (int r = TERMS - 1; r >= 0; r--) {
            double v = solve[r * w + TERMS];
            for (int k = r + 1; k < TERMS; k++) {
                v -= solve[r * w + k] * beta[k];
            }
            beta[r] = v / solve[r * w + r];
        }
        return !Double.isNaN(beta[0]) && !Double.isNaN(beta[4]);
    }

    private void reset() {
        for (int k = 0; k < TERMS * TERMS; k++) {
            xtx[k] = 0.0D;
        }
        for (int k = 0; k < TERMS; k++) {
            xty[k] = 0.0D;
        }
        rows = 0;
    }

    private static double wrap(double degrees) {
        return degrees - 360.0D * Math.floor(degrees / 360.0D + 0.5D);
    }

    SubCheck check() {
        return check;
    }

    /** Windows of {@value #WINDOW} fight ticks judged. */
    long judged() {
        return judged;
    }

    /** Largest share minus momentum of any judged window (research), or -Infinity. */
    double maxScore() {
        return maxScore;
    }
}
