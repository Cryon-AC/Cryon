package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * AimO: the yaw follows the attacked player tick after tick while the pitch does not move at all (an aim assist that
 * turns the yaw only, with the hand off the mouse). Its turns can be whole mouse steps, so the GCD checks see a mouse;
 * but a hand that tracks a player across the screen moves the mouse along a slanted, wobbling line, and the 1.8.9
 * client applies every vertical count to the pitch ({@code EntityRenderer.updateCameraAndRender},
 * {@code Entity.setAngles}).
 *
 * <p>A run: consecutive ticks in a fight (an attack on the same player within {@value #COMBAT_TICKS} ticks) whose pitch
 * is the exact float of the tick before, not clamped at +-90 (a hand that pushes the view past straight up or down
 * leaves the pitch there while the yaw turns). A tick of the run <b>tracks</b> when the player's horizontal bearing
 * from the eye ({@value #MIN_DISTANCE}-{@value #MAX_DISTANCE} blocks away, client view, first branch) moved by at least
 * {@value #MIN_BEARING} degrees since the tick before, the yaw turned the same way, and the yaw now lies inside the
 * player's box seen from the eye ({@code atan(0.4 / distance)} of the bearing). A tick whose yaw turned and ended off
 * the box, or with the target out of range, is <b>off</b> target. Every <i>limit</i> tracking ticks of one run with at
 * most half as many off-target ticks fail; the limit is {@code margin}, or {@value #TICKS_PER_STEP_DEGREE} ticks per
 * degree of mouse step when that is more (see {@link #limit}). A server rotation, riding, spectator, an unknown look,
 * another target, the end of the fight or any pitch change ends the run; ticks without a yaw turn neither count nor end
 * it; a run with {@value #JUDGED} or more tracking ticks that never failed passes. No allocation after construction;
 * one {@code atan2}, one {@code atan} and one square root per fight tick.
 *
 * <p>Measured 2026-12-21 on the 180 corpus and archive traces (every one of them with a human hand on the mouse): at
 * most 6 tracking ticks in one run. One legit player (~200 ms, 25 min) swings the yaw for 140 ticks with a frozen pitch
 * (pure sideways mouse moves while circling a player at 0.2-1.8 blocks); its yaw is off the box on almost every turn.
 * The simulated hand at 200 % sensitivity reaches 20 (limit 50 there). See {@code docs/checks/aim.md}.
 */
final class FrozenPitchCheck {

    static final int COMBAT_TICKS = 20;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;
    /** Half the width the crosshair hits seen from the eye: the 0.6 box plus the 0.1 the ray test adds on each side. */
    static final double HALF_WIDTH = 0.4D;
    /** Least change of the target's bearing (degrees per tick) that the yaw must follow to track. */
    static final double MIN_BEARING = 0.25D;
    /** Tracking ticks a run must reach to count as judged (pass) when it never failed. */
    static final int JUDGED = 3;
    /** A failure weighs this much: the second failure (also 2 x margin tracking ticks in one run) is confirmed. */
    static final double WEIGHT = 2.0D;
    /**
     * Tracking ticks per degree of mouse step that fail when that is more than {@code margin}. A coarse step (high
     * sensitivity, one count up to 0.61 degrees) leaves a hand's small vertical wobble under one count for longer: the
     * simulated hand's longest run is about 40 ticks per degree of step (17 at 200 %), so 80 keeps twice that.
     */
    static final double TICKS_PER_STEP_DEGREE = 80.0D;
    /** The mouse step at 200 % sensitivity, the largest the options slider allows ({@code 0.15 * 0.8^3 * 8}). */
    static final double SLIDER_MAX_STEP = 0.6144D;
    /** Once {@link #anyStep} knows a step it is re-fitted every this many pitch changes, not every eighth. */
    static final int REFIT = 32;

    private final SubCheck check = new SubCheck(CheckType.AIM_O);
    /**
     * The step learnt from every pitch change, fights included, while the calm one is unknown (a trace or session that
     * starts with a fight). A hand's pitch changes are whole counts in a fight too; a camera that is not the mouse alone
     * (cinematic, zoom, an aimbot's pitch) fits no step and leaves the largest one in place.
     */
    private final MouseStep anyStep = new MouseStep();
    private int anySamples;

    private long tick;
    private long lastAttackTick = Long.MIN_VALUE / 2;
    private int target = -1;

    private boolean havePrev;
    private float prevYaw;
    private float prevPitch;
    private boolean haveBearing;
    private double prevBearing;

    private int tracked;
    private int off;
    private double bearingPath;
    private double yawPath;
    /** The smallest yaw turn of the run: whole mouse counts, so never below the real step. */
    private double minTurn = Double.POSITIVE_INFINITY;
    private int failedInRun;

    private int longestRun;
    private double longestRunYaw;
    private long judged;

    /**
     * @param attacked the first known player attacked in this tick, or -1
     * @param gap      the most ticks beyond one since the last call ({@link PlayerContext#tickGap}): the fight window
     *                 counts the most ticks; the ticks skipped kept the look, so the run goes on, but the bearing moved
     *                 over all of them and this tick cannot track
     * @param step     the mouse step learnt from calm pitch changes (degrees), or 0 while unknown
     */
    void onTick(PlayerContext player, CheckSettings s, int attacked, boolean unknown, boolean forced, int gap,
                double step, ViolationSink sink) {
        tick += 1L + gap;
        if (!s.enabled) {
            endRun(s);
            havePrev = false;
            haveBearing = false;
            return;
        }
        if (attacked >= 0) {
            if (attacked != target) {
                endRun(s);
                haveBearing = false;
                target = attacked;
            }
            lastAttackTick = tick;
        }
        SelfState self = player.self();
        boolean usable = self.hasLook() && self.hasPosition() && !unknown && !forced && !player.selfPossiblyRiding();
        float yaw = self.yaw();
        float pitch = self.pitch();
        boolean frozen = usable && havePrev && pitch == prevPitch && pitch > -90.0F && pitch < 90.0F
                && tick - lastAttackTick <= COMBAT_TICKS;
        double dYaw = Math.IEEEremainder((double) yaw - (double) prevYaw, 360.0D);
        if (step <= 0.0D && usable && havePrev && Math.abs(pitch) < 90.0D - RotationCheck.CLAMP_GUARD
                && Math.abs(prevPitch) < 90.0D - RotationCheck.CLAMP_GUARD) {
            double dPitch = Math.abs((double) pitch - (double) prevPitch);
            if (dPitch > 2.0D * MouseStep.PITCH_TOLERANCE) {
                anyStep.add(dPitch);
                if (!anyStep.known() || ++anySamples % REFIT == 0) {
                    anyStep.update();
                }
            }
        }
        havePrev = usable;
        prevYaw = yaw;
        prevPitch = pitch;
        if (!frozen) {
            endRun(s);
        } else if (dYaw != 0.0D && Math.abs(dYaw) < minTurn) {
            minTurn = Math.abs(dYaw);
        }
        TrackedPlayer t = usable && target >= 0 ? player.entities().get(target) : null;
        if (t == null || t.branchCount() == 0 || t.degraded()) {
            haveBearing = false;
            if (frozen && dYaw != 0.0D) {
                off++;
            }
            return;
        }
        double dx = t.branchX(0) - self.x();
        double dz = t.branchZ(0) - self.z();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            haveBearing = false;
            if (frozen && dYaw != 0.0D) {
                off++;
            }
            return;
        }
        double bearing = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        double dBearing = Math.IEEEremainder(bearing - prevBearing, 360.0D);
        boolean bearingKnown = haveBearing;
        haveBearing = true;
        prevBearing = bearing;
        if (!frozen || dYaw == 0.0D) {
            return;
        }
        double error = Math.IEEEremainder(bearing - yaw, 360.0D);
        if (Math.abs(error) > Math.toDegrees(Math.atan(KillAuraChecks.crosshairHalfWidth(player, t, HALF_WIDTH) / distance))) {
            off++;
            return;
        }
        if (gap > 0 || !bearingKnown || Math.abs(dBearing) < MIN_BEARING || dYaw * dBearing <= 0.0D) {
            return;
        }
        tracked++;
        bearingPath += Math.abs(dBearing);
        yawPath += Math.abs(dYaw);
        if (tracked > longestRun) {
            longestRun = tracked;
            longestRunYaw = yawPath;
        }
        int limit = limit(s, step);
        if (tracked >= (failedInRun + 1) * limit && 2 * off <= tracked) {
            failedInRun++;
            check.failWeighted(player, s, sink, WEIGHT, tracked, String.format(
                    "yaw followed the target for %d ticks (%.0f degrees of its motion) with the pitch frozen at %.4f"
                            + " (%d turns off it; limit %d)", tracked, bearingPath, pitch, off, limit));
        }
    }

    /**
     * Tracking ticks per failure: {@code margin}, or {@value #TICKS_PER_STEP_DEGREE} per degree of the step when more.
     * The step is the learnt one, raised to the run's smallest turn (whole counts, so never below the real step) up to
     * twice the learnt step and {@link #SLIDER_MAX_STEP}: a learnt step that is half the real one, or one learnt before
     * a sensitivity change, cannot lower the limit much. While no calm step is learnt, the one from every pitch change;
     * while neither is: the largest {@link MouseStep} knows.
     */
    private int limit(CheckSettings s, double calm) {
        double learnt = calm > 0.0D ? calm : anyStep.step();
        double step = learnt > 0.0D
                ? Math.max(learnt, Math.min(minTurn, Math.min(2.0D * learnt, SLIDER_MAX_STEP)))
                : MouseStep.MAX_STEP;
        // The float of a learnt step is a hair above the decimal one (0.15 is learnt as 0.1500000034).
        return Math.max(Math.max(1, (int) Math.ceil(s.margin)), (int) Math.ceil(TICKS_PER_STEP_DEGREE * step - 1e-3D));
    }

    private void endRun(CheckSettings s) {
        if (tracked >= JUDGED) {
            judged++;
            if (failedInRun == 0 && s.enabled) {
                check.pass(s);
            }
        }
        tracked = 0;
        off = 0;
        bearingPath = 0.0D;
        yawPath = 0.0D;
        minTurn = Double.POSITIVE_INFINITY;
        failedInRun = 0;
    }

    SubCheck check() {
        return check;
    }

    long judged() {
        return judged;
    }

    /** The yaw turned on the tracking ticks of the longest run, in degrees (research). */
    double longestRunYaw() {
        return longestRunYaw;
    }

    /** The step learnt from every pitch change while the calm one was unknown, or 0 (research). */
    double fallbackStep() {
        return anyStep.step();
    }

    /** The most tracking ticks seen in one run (research). */
    int longestRun() {
        return longestRun;
    }
}
