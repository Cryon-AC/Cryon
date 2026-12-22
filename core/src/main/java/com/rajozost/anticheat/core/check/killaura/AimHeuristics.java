package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * AimD and AimH: aim heuristics on combat rotations. A rotation is judged while the player attacked within the
 * last {@value #COMBAT_TICKS} ticks. Each limit sits just above the most any human did in the corpus and the project
 * traces (2026-11-22: 145 traces). See {@code docs/checks/killaura.md}.
 *
 * <ul>
 *   <li>AimD: {@value #REPEAT_LIMIT} of the last {@value #REPEAT_WINDOW} combat yaw turns of half a degree or more
 *       (at high sensitivity {@value #REPEAT_MIN_STEPS} mouse steps or more) are the exact same float;
 *       {@value #REPEAT_LIMIT_COARSE} from about 102 % sensitivity, else {@value #REPEAT_LIMIT_EVENTS} for a client
 *       that turns on every cursor event ({@link Protocols#turnsPerCursorEvent}).</li>
 *   <li>AimH: {@value #PROP_RUN} yaw turns in a row are one share {@code k} of the angle left to the attacked player's
 *       centre (each within one mouse step, angle at least {@value #PROP_MIN_ERROR} degrees, k between
 *       {@value #PROP_MIN_SHARE} and {@value #PROP_MAX_SHARE}): smoothing that moves k % of the remaining angle per
 *       tick, also against a moving target and with turns rounded to mouse steps.</li>
 * </ul>
 * GCD (rotations that are not whole mouse steps) is KillAuraD; snaps are KillAuraF.
 */
final class AimHeuristics {

    static final int COMBAT_TICKS = 20;
    static final double REPEAT_MIN = 0.5D;
    /**
     * High sensitivity (a learnt mouse step of {@value #REPEAT_COARSE_STEP} degree or more, about 130 % and up): AimD
     * counts only turns of {@value #REPEAT_MIN_STEPS} steps or more. At 150-200 % one step is 0.33-0.61 degree, and a
     * hand tracking a target turns by the same few counts tick after tick (exact repeats of a whole-step float).
     */
    static final double REPEAT_COARSE_STEP = 0.25D;
    static final double REPEAT_MIN_STEPS = 8.0D;
    static final int REPEAT_WINDOW = 20;
    /** Humans: at most 4 equal turns in 20. */
    static final int REPEAT_LIMIT = 6;
    /**
     * 1.13-1.20.4 ({@link Protocols#turnsPerCursorEvent}): a turn of the same count total is the same float whatever
     * the frames, where 1.8.9's float also depends on how the frames split the counts. The simulated hand
     * (ViaAimSimulationTest, 34 profiles x 10 seeds) makes 6 equal turns in 20 in 174-182 windows per cursor event
     * against 74-89 per frame, and 7 in fewer than 1.8.9 makes 6.
     */
    static final int REPEAT_LIMIT_EVENTS = 7;
    /**
     * The coarser the mouse, the fewer counts a hand's turns differ by, and the more of them are equal by chance. From
     * this step on (about 102 %; 100 % is 0.15 degree) {@value #REPEAT_LIMIT_COARSE} equal turns fail.
     */
    static final double REPEAT_STEP_HIGH = 0.155D;
    /**
     * Simulated hand at 104-130 % and 60-300 FPS ({@code AimSensitivityTest}): 6 equal turns confirmed up to 16 of 16
     * two-minute fights at 120 %, 8 still 3 of 16, 9 none.
     */
    static final int REPEAT_LIMIT_COARSE = 9;
    /** AimH: legit traces at most 3 in a row (all 199 traces at most 4). */
    static final int PROP_RUN = 5;
    /** Ticks in a row without a yaw turn that a run of AimH skips. */
    static final int PROP_MAX_IDLE = 2;
    static final double PROP_MIN_ERROR = 5.0D;
    static final double PROP_MIN_SHARE = 0.05D;
    static final double PROP_MAX_SHARE = 0.95D;
    /** Residual allowed per turn on top of one mouse step. */
    static final double PROP_SLACK = 0.01D;
    /**
     * Up to this mouse step (about 102 % sensitivity) a run weighs 2, above it 2 x (this / step)^2: each turn may be one
     * step off, so with coarse steps a hand's turns fit a share by chance.
     */
    static final double PROP_FULL_STEP = 0.155D;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;

    private final SubCheck repeat = new SubCheck(CheckType.AIM_D);
    private final SubCheck proportional = new SubCheck(CheckType.AIM_H);

    private long tick;
    private long lastAttackTick = Long.MIN_VALUE / 2;
    private int target = -1;

    private boolean havePrev;
    private float prevYaw;

    private int prevTargetId = -1;

    private final double[] repeatWindow = new double[REPEAT_WINDOW];
    private int repeatCount;
    private int repeatNext;

    private long judged;

    // AimH: the angle left to the target after the previous tick, and the current run of proportional turns.
    private boolean haveError;
    private double prevError;
    private final ShareRun propRun = new ShareRun(PROP_RUN);
    private long judgedProportional;

    void onAttack(int targetId) {
        target = targetId;
    }

    /**
     * {@code gap}: the most ticks beyond one since the last call ({@link PlayerContext#tickGap}). {@link #tick} counts
     * the most ticks, so a turn is judged only while an attack surely lies within {@value #COMBAT_TICKS} ticks.
     * A span that may hold more than one tick starts every run of consecutive ticks over;
     * its turn is still one tick's (a tick without a flying packet did not turn).
     */
    void onTick(PlayerContext player, CheckConfig cfg, boolean attacked, boolean unknown, boolean forced, int gap,
                double mouseStep, ViolationSink sink) {
        tick += 1L + gap;
        if (attacked) {
            lastAttackTick = tick;
        }
        SelfState self = player.self();
        boolean usable = self.hasLook() && self.hasPosition() && !unknown && !forced && !player.selfPossiblyRiding();
        float yaw = self.yaw();
        if (!usable || !havePrev) {
            reset();
            havePrev = usable;
            prevYaw = yaw;
            return;
        }
        double dYaw = Math.IEEEremainder((double) yaw - (double) prevYaw, 360.0D);
        prevYaw = yaw;
        if (gap > 0) {
            reset();
        }
        if (tick - lastAttackTick > COMBAT_TICKS) {
            reset();
            return;
        }
        judged++;
        repeated(player, cfg.get(CheckType.AIM_D), dYaw, mouseStep, sink);

        TrackedPlayer t = target >= 0 ? player.entities().get(target) : null;
        if (t == null || t.branchCount() == 0 || t.degraded()) {
            haveError = false;
            propRun.clear();
            return;
        }
        double dx = t.branchX(0) - self.x();
        double dz = t.branchZ(0) - self.z();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            haveError = false;
            propRun.clear();
            return;
        }
        double targetYaw = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        boolean sameTarget = prevTargetId == target;
        prevTargetId = target;
        double error = Math.IEEEremainder(targetYaw - yaw, 360.0D);
        if (sameTarget && haveError && mouseStep > 0.0D) {
            proportional(player, cfg.get(CheckType.AIM_H), dYaw, prevError, mouseStep, sink);
        } else {
            propRun.clear();
        }
        haveError = true;
        prevError = error;
    }

    /**
     * AimH: extends the run with this turn if it and every turn of the run fit {@code turn = k * error} for one
     * least-squares k within one mouse step; else the run starts over with this turn alone (if it can start one). Up to
     * {@value #PROP_MAX_IDLE} ticks in a row without a yaw turn are skipped (a slow smoothing that turns every second
     * tick, or rounds a share below half a mouse step to 0); a turn away from the target, a longer pause or an angle
     * below {@value #PROP_MIN_ERROR} degrees ends the run. Every judged turn that does not complete a run passes, so runs
     * count by how often they come.
     */
    private void proportional(PlayerContext player, CheckSettings s, double turn, double error, double step,
                              ViolationSink sink) {
        int result = propRun.feed(turn, error, step);
        if (result == ShareRun.NONE) {
            return;
        }
        judgedProportional++;
        if (result != ShareRun.FULL) {
            if (s.enabled) {
                proportional.pass(s);
            }
        } else if (s.enabled) {
            double fine = Math.min(1.0D, PROP_FULL_STEP / step);
            proportional.failWeighted(player, s, sink, 2.0D * fine * fine, 1.0D, String.format(
                    "%d yaw turns in a row were %.3f of the angle left to #%d (last: %.2f of %.2f deg, step %.4f)",
                    PROP_RUN, propRun.share(), target, turn, error, step));
            propRun.clear();
        }
    }

    private void repeated(PlayerContext player, CheckSettings s, double dYaw, double step, ViolationSink sink) {
        if (Math.abs(dYaw) < (step >= REPEAT_COARSE_STEP ? REPEAT_MIN_STEPS * step : REPEAT_MIN)) {
            return;
        }
        int same = 1;
        for (int i = 0; i < repeatCount; i++) {
            if (repeatWindow[i] == dYaw) {
                same++;
            }
        }
        repeatWindow[repeatNext] = dYaw;
        repeatNext = (repeatNext + 1) % REPEAT_WINDOW;
        if (repeatCount < REPEAT_WINDOW) {
            repeatCount++;
        }
        if (!s.enabled) {
            return;
        }
        int limit = step >= REPEAT_STEP_HIGH ? REPEAT_LIMIT_COARSE
                : Protocols.turnsPerCursorEvent(player.protocol()) ? REPEAT_LIMIT_EVENTS : REPEAT_LIMIT;
        if (same >= limit) {
            repeat.fail(player, s, sink, 1.0D, String.format(
                    "%d of the last %d combat yaw turns were exactly %.4f deg", same, repeatCount, dYaw));
            repeatCount = 0;
            repeatNext = 0;
        } else {
            repeat.pass(s);
        }
    }

    private void reset() {
        haveError = false;
        propRun.clear();
    }

    SubCheck check(CheckType type) {
        switch (type) {
            case AIM_D:
                return repeat;
            case AIM_H:
                return proportional;
            default:
                throw new IllegalArgumentException(type.id());
        }
    }

    /** AimH: turns towards the target judged. */
    long judgedProportional() {
        return judgedProportional;
    }

    /** Combat rotations judged. */
    long judged() {
        return judged;
    }
}
