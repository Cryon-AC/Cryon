package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.MouseStep;
import com.rajozost.anticheat.core.util.Angles;

/**
 * AimP's sign of an aim assist that turns the yaw only, with the hand off the mouse: the yaw follows the opponent tick
 * after tick while the pitch does not move at all, or turns a full circle in a fight without one pitch count, wherever
 * the opponent is. See {@code docs/checks/aim.md}.
 */
final class FrozenPitchCheck {

    static final int COMBAT_TICKS = 20;
    /** Least change of the opponent's bearing (degrees per tick) that the yaw must follow to track. */
    static final double MIN_BEARING = 0.25D;
    /** Tracking ticks of one run that fail (again at twice, three times ...); legit at most 6. */
    static final int TICKS = 12;
    /** Tracking ticks a run must reach to count as judged. */
    static final int JUDGED = 3;
    /** The second failure (also twice the limit in one run) is confirmed. */
    static final double WEIGHT = 2.0D;
    /**
     * Tracking ticks per degree of mouse step that fail when that is more than {@link #TICKS}: a coarse step (up to
     * 0.61 degrees) leaves a hand's vertical wobble under one count for longer. The simulated hand's longest run is
     * about 40 per degree.
     */
    static final double TICKS_PER_STEP_DEGREE = 80.0D;
    /** The mouse step at 200 % sensitivity, the largest the options slider allows ({@code 0.15 * 0.8^3 * 8}). */
    static final double SLIDER_MAX_STEP = 0.6144D;
    /** Once {@link #anyStep} knows a step it is re-fitted every this many pitch changes, not every eighth. */
    static final int REFIT = 32;

    /**
     * Yaw turned in one run (degrees, whatever the aim's error) that fails, again at twice, three times ...: a hand on
     * the mouse never turns this far without one vertical count (at most 323 in 2,219 players' 282 hours).
     */
    static final double CIRCLE = 360.0D;
    /** Turning ticks it must take: a flick alone is no run. */
    static final int CIRCLE_TICKS = 12;

    private final SubCheck check;
    /**
     * The step learnt from every pitch change, fights included, while the calm one is unknown (a session that starts
     * with a fight). A camera that is not the mouse alone fits no step and leaves the largest one in place.
     */
    private final MouseStep anyStep = new MouseStep();
    private int anySamples;

    private int tracked;
    private int off;
    private double bearingPath;
    /** All yaw turned in the run, in how many ticks, and the full circles of it that failed. */
    private double yawPath;
    private int turns;
    private int circles;
    private double longestPath;
    /** The smallest yaw turn of the run: whole mouse counts, so never below the real step. */
    private double minTurn = Double.POSITIVE_INFINITY;
    private int failedInRun;
    private int longestRun;
    private long judgedRuns;

    FrozenPitchCheck(SubCheck check) {
        this.check = check;
    }

    /** {@code step}: the mouse step learnt from calm pitch changes (degrees), or 0 while unknown. */
    void onTick(AimTick t, double step) {
        if (step <= 0.0D && t.turned()) {
            learn(t);
        }
        boolean frozen = t.turned() && t.pitchTurn == 0.0D && Math.abs(t.pitch) < 90.0F && t.fighting(COMBAT_TICKS)
                && check.settings().enabled;
        if (!frozen || t.opponent != t.before().opponent) {
            endRun();
        }
        // A tick skipped before this one kept the look, so the run goes on.
        if (!frozen || t.yawTurn == 0.0D) {
            return;
        }
        double turn = Math.abs(t.yawTurn);
        minTurn = Math.min(minTurn, turn);
        turnedFurther(t, turn);
        if (!t.inRange() || Math.abs(t.offset)
                > Math.toDegrees(Math.atan(AimTick.crosshairHalfWidth(t.player, t.target) / t.distance))) {
            off++;
            return;
        }
        double moved = t.follows() && t.before().inRange() ? Angles.wrap(t.bearing - t.before().bearing) : 0.0D;
        if (Math.abs(moved) < MIN_BEARING || t.yawTurn * moved <= 0.0D) {
            return;
        }
        tracked++;
        bearingPath += Math.abs(moved);
        longestRun = Math.max(longestRun, tracked);
        int limit = limit(step);
        if (tracked >= (failedInRun + 1) * limit && 2 * off <= tracked) {
            failedInRun++;
            check.failWeighted(t.player, WEIGHT, check.settings().margin * tracked / limit, String.format(
                    "yaw followed the target for %d ticks (%.0f degrees of its motion) with the pitch frozen at %.4f"
                            + " (%d turns off it; limit %d)", tracked, bearingPath, t.pitch, off, limit));
        }
    }

    private void turnedFurther(AimTick t, double turn) {
        if (!(t.distance <= AimTick.MAX_DISTANCE)) {
            return;
        }
        yawPath += turn;
        turns++;
        longestPath = Math.max(longestPath, yawPath);
        if (turns < CIRCLE_TICKS || yawPath < (circles + 1) * CIRCLE) {
            return;
        }
        circles = (int) (yawPath / CIRCLE);
        check.failWeighted(t.player, WEIGHT, check.settings().margin * yawPath / CIRCLE, String.format(
                "yaw turned %.0f degrees over %d ticks of a fight with the pitch frozen at %.4f", yawPath, turns, t.pitch));
    }

    private void learn(AimTick t) {
        double limit = 90.0D - RotationCheck.CLAMP_GUARD;
        double turn = Math.abs(t.pitchTurn);
        if (Math.abs(t.pitch) < limit && Math.abs(t.before().pitch) < limit
                && turn > 2.0D * MouseStep.PITCH_TOLERANCE) {
            anyStep.add(turn);
            if (!anyStep.known() || ++anySamples % REFIT == 0) {
                anyStep.update();
            }
        }
    }

    /**
     * Tracking ticks per failure. The step is the learnt one, raised to the run's smallest turn (whole counts) up to
     * twice the learnt step and {@link #SLIDER_MAX_STEP}: a learnt step that is half the real one, or older than a
     * change of the sensitivity, cannot lower the limit much. While none is learnt: the largest {@link MouseStep}
     * knows.
     */
    private int limit(double calm) {
        double learnt = calm > 0.0D ? calm : anyStep.step();
        double step = learnt > 0.0D
                ? Math.max(learnt, Math.min(minTurn, Math.min(2.0D * learnt, SLIDER_MAX_STEP)))
                : MouseStep.MAX_STEP;
        // The float of a learnt step is a hair above the decimal one (0.15 is learnt as 0.1500000034).
        return Math.max(TICKS, (int) Math.ceil(TICKS_PER_STEP_DEGREE * step - 1e-3D));
    }

    private void endRun() {
        judgedRuns += tracked >= JUDGED ? 1 : 0;
        tracked = 0;
        off = 0;
        bearingPath = 0.0D;
        yawPath = 0.0D;
        turns = 0;
        circles = 0;
        minTurn = Double.POSITIVE_INFINITY;
        failedInRun = 0;
    }

    /** Runs with {@value #JUDGED} or more tracking ticks (tests). */
    long judged() {
        return judgedRuns;
    }

    /** The step learnt from every pitch change while the calm one was unknown, or 0 (tests). */
    double fallbackStep() {
        return anyStep.step();
    }

    /** The most yaw turned in one run, degrees (tests). */
    double longestPath() {
        return longestPath;
    }

    /** The most tracking ticks seen in one run (tests). */
    int longestRun() {
        return longestRun;
    }
}
