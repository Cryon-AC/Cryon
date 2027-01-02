package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;

/**
 * AimP's third sign: the pitch follows an opponent who jumps, is knocked up or lands within 150 ms of the first frame
 * that shows it. Those moves are the largest and the least foreseeable of a fight, and people hardly follow them: in
 * that time a hand turns 0.14 degrees for each one the opponent's direction moved (median of 2,045 players), an aura
 * about 1.
 *
 * <p>The same question as {@link ReflexCheck} asks of the yaw, in windows half as long and with one tick more to
 * answer, but against what the quickest hands do ({@link #HAND}) and not against none. How surely the turns just before
 * the move show that it was foreseen is taken off, and the windows add up ({@link WindowEvidence}), as there. See
 * {@code docs/checks/aim.md}. 9 KB from the first fight tick, four 14 x 14 solves per window.
 */
final class PitchReflexCheck {

    static final int WINDOW = 200;
    /** Degrees a hand may turn, within 150 ms, for each degree the opponent's direction moved up or down. */
    static final double HAND = 0.6D;
    /** And in the tick of the move itself, which no hand has seen yet. */
    static final double HAND_IN_TICK = 0.35D;
    /** Ticks after a move in which its answer is looked for: 150 ms. */
    private static final int ANSWER = 3;
    /** An opponent at arm's length who jumps moves this many degrees in a tick; more is no jump. */
    private static final float MOST = 45.0F;

    private final SubCheck check;
    private final ReflexFit fit = new ReflexFit(WINDOW, ANSWER, 90.0F, MOST, MOST);
    /** The eye, and the pitch of a look from it at the opponent's middle, in the tick before. */
    private double eyeBefore;
    private double aimBefore;

    private final WindowEvidence evidence;
    private long judgedWindows;

    /** {@code evidence}: that of the yaw too ({@link ReflexCheck}). */
    PitchReflexCheck(SubCheck check, WindowEvidence evidence) {
        this.check = check;
        this.evidence = evidence;
    }

    void onTick(AimTick t) {
        if (!check.settings().enabled || t.target == null || !t.fighting(ReflexCheck.COMBAT_TICKS)) {
            fit.stop();
            return;
        }
        if (!t.follows()) {
            fit.stop();
        }
        double eye = t.player.self().eyeY();
        double middle = t.target.branchY(0) + t.target.height() / 2.0D;
        double aim = pitch(eye - middle, t.distance);
        double turned = 0.0D;
        double moved = 0.0D;
        double walked = 0.0D;
        if (!fit.starts()) {
            // The opponent's move seen from where the player's eye was, then the eye's own.
            AimTick before = t.before();
            double dx = t.target.branchX(0) - before.x;
            double dz = t.target.branchZ(0) - before.z;
            double seen = pitch(eyeBefore - middle, Math.sqrt(dx * dx + dz * dz));
            turned = t.pitchTurn;
            moved = seen - aimBefore;
            walked = aim - seen;
        }
        eyeBefore = eye;
        aimBefore = aim;
        // Far off to the side, or in a flick, the pitch follows nobody.
        boolean near = Math.abs(t.offset) <= ReflexCheck.MAX_ERROR;
        boolean sure = t.target.branchCount() == 1 && Math.abs(t.yawTurn) <= ReflexCheck.MAX_TURN;
        if (fit.tick(turned, moved, walked, aim - t.pitch, near, sure)) {
            if (fit.judgeable()) {
                judge(t);
            }
            fit.clear();
        }
    }

    /** The pitch of a look {@code down} blocks down over {@code far} blocks. */
    private static double pitch(double down, double far) {
        return Math.toDegrees(Math.atan2(down, far));
    }

    private void judge(AimTick t) {
        double foreseen = Math.max(0.0D, fit.value(-1, 2));
        double late = score(1, ANSWER, HAND) - foreseen;
        double lateAnswer = fit.coefficient();
        double early = ReflexCheck.FORESIGHT * Math.max(0.0D, fit.value(-1, 1));
        double same = score(0, 1, HAND_IN_TICK) - early;
        if (Double.isNaN(late + same)) {
            return;
        }
        judgedWindows++;
        // The yaw's windows alone take from the buffer: an assist that leaves the pitch alone passes here.
        if (!evidence.pitch(late, same, check.settings().margin)) {
            return;
        }
        boolean inTick = evidence.inTick();
        check.failWeighted(t.player, ReflexCheck.weight(evidence), evidence.value(), String.format(
                "aim went %.2f deg up or down per deg the target had newly moved %s (%d fight ticks, a hand: under"
                        + " %.2f deg)", inTick ? fit.coefficient() : lateAnswer,
                inTick ? "in that same tick" : "within 150 ms of seeing it", evidence.ticks(),
                inTick ? HAND_IN_TICK : HAND));
    }

    /** How surely the turn of the {@code length} ticks {@code from} ticks after a move on answers more than a hand. */
    private double score(int from, int length, double hand) {
        double none = fit.value(from, length);
        return Double.isNaN(none) ? Double.NaN : (fit.coefficient() - hand) / fit.deviation();
    }

    long judgedWindows() {
        return judgedWindows;
    }
}
