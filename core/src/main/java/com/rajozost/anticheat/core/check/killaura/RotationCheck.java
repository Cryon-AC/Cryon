package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.MouseStep;

/**
 * KillAuraD: rotations in combat that are not whole mouse steps ({@link MouseStep}) while the player's other rotations
 * are. An aura that computes angles towards its target sends arbitrary floats; a mouse can only turn by whole steps.
 * See {@code docs/checks/killaura.md}.
 *
 * <p>Rotations with an attack within {@value #CONTEXT_TICKS} ticks are "combat", those with none within
 * {@value #CALM_TICKS} are "calm". A calm one that is no whole step means the camera is not driven by the mouse alone
 * right now (cinematic camera, OptiFine zoom, a sensitivity change): the check disarms until
 * {@value #ARM_ROTATIONS} whole-step rotations were seen again. Combat ones that are no whole steps are held as a run;
 * those between the two, and changes smaller than one step on every axis, neither join nor end it. The run is judged
 * once {@value #CONFIRM_ROTATIONS} whole-step rotations in a row followed it, so plain mouse movement bounds it on both
 * sides, or once it lasted {@value #MAX_RUN_TICKS} ticks. It is dropped if it is too short to tell, glides like a
 * smoothed camera, is made of whole steps of another sensitivity, or crosses a server rotation, a span that is not
 * judged or a change of the step. A run is one failure, however many rotations it holds.
 *
 * <p>Pitch is the main axis: it is clamped to +-90 degrees, so its float rounding stays tiny. Yaw is used only while
 * its magnitude keeps rounding well below a step.
 */
final class RotationCheck {

    static final int CONTEXT_TICKS = 2;
    static final int CALM_TICKS = 20;
    static final int ARM_ROTATIONS = 10;
    static final int CONFIRM_ROTATIONS = 4;
    /** Usable angle changes a run needs before it is judged: enough to rule out the steps of another sensitivity. */
    static final int MIN_RUN_VALUES = 6;
    static final int MAX_RUN_TICKS = 200;
    /** Runs at least this long whose changes keep their direction are taken for a smoothed camera. */
    static final int SMOOTH_MIN_RUN = 3;
    /** Pitch closer than this to +-90 degrees is not used: a frame inside the tick may have been clamped. */
    static final double CLAMP_GUARD = 15.0D;
    /** The most a zoom divides the mouse step by (the spyglass). */
    private static final int MAX_ZOOM = 8;
    /** Two consecutive changes of a run glide when the angle between them is below this. */
    private static final double GLIDE_COS = Math.cos(Math.toRadians(35.0D));

    // What a change is: unusable, whole steps, a whole number of half or third steps, or neither.
    private static final int UNUSABLE = 0;
    private static final int ON = 1;
    /** A wrong estimate (twice or three times the real step) would also give this, so it never counts as failed. */
    private static final int AMBIGUOUS = 2;
    private static final int OFF = 3;

    private final SubCheck check;
    private final MouseStep mouse = new MouseStep();
    /** Flying packets so far, and the last with an attack. */
    private long packets;
    private long lastAttack = Long.MIN_VALUE / 2;
    private int mouseRotations;
    private int stepChanges;

    // Combat rotations that were not whole steps, waiting for CONFIRM_ROTATIONS mouse rotations in a row.
    private int runLength;
    private int runValues;
    private boolean runArmed;
    private long runStart;
    private int confirmations;
    // Allocated with the first run: its changes (NaN if not usable), and what they are off whole steps.
    private double[] runYaw;
    private double[] runPitch;
    private double[] runYawRounding;
    private double[] runOff;
    // Scratch for otherStep.
    private double[] stepValues;
    private double[] stepRounding;

    RotationCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick now) {
        packets++;
        if (now.attack) {
            lastAttack = packets;
        }
        // The tick whose context on both sides is known now.
        AimTick t = now.back(CALM_TICKS);
        AimTick from = t.before();
        if (!t.look || !from.hasLook) {
            // A server rotation, a span that is not judged or a missing rotation: nothing before it can be bounded.
            dropRun();
            return;
        }
        double yaw = (double) t.yaw - (double) from.yaw;
        double pitch = (double) t.pitch - (double) from.pitch;
        if (yaw != 0.0D || pitch != 0.0D) {
            boolean calm = packets - lastAttack > 2 * CALM_TICKS;
            judge(now, t, yaw, pitch, calm, !calm && inCombat(now, t));
        }
    }

    private static boolean inCombat(AimTick now, AimTick t) {
        for (int k = CALM_TICKS - CONTEXT_TICKS; k <= CALM_TICKS + CONTEXT_TICKS; k++) {
            AimTick u = now.back(k);
            if (u.attack && Math.abs(u.clock - t.clock) <= CONTEXT_TICKS) {
                return true;
            }
        }
        return false;
    }

    private void judge(AimTick now, AimTick t, double dYaw, double dPitch, boolean calm, boolean combat) {
        AimTick from = t.before();
        boolean pitchFine = Math.abs(from.pitch) < 90.0D - CLAMP_GUARD && Math.abs(t.pitch) < 90.0D - CLAMP_GUARD;
        if (calm && pitchFine && Math.abs(dPitch) > 2.0D * MouseStep.PITCH_TOLERANCE) {
            mouse.add(Math.abs(dPitch));
            mouse.update();
        }
        if (!mouse.known()) {
            return;
        }
        if (mouse.changes() != stepChanges) {
            // The sensitivity changed: rotations held against the old step mean nothing now.
            stepChanges = mouse.changes();
            mouseRotations = 0;
            dropRun();
        }
        double step = mouse.step();
        double yawRounding = Math.max(MouseStep.PITCH_TOLERANCE, MouseStep.YAW_TOLERANCE_ULPS
                * Math.ulp(Math.max(Math.abs(from.yaw), Math.abs(t.yaw))));
        double yaw = yawRounding < step / 8.0D ? dYaw : Double.NaN;
        double pitch = pitchFine ? dPitch : Double.NaN;
        int yawClass = classify(yaw, yawRounding);
        int pitchClass = classify(pitch, MouseStep.PITCH_TOLERANCE);
        if (pitchClass == UNUSABLE && yawClass == UNUSABLE) {
            return;
        }
        if (Math.max(pitchClass, yawClass) == ON) {
            mouseRotations++;
            if (runLength > 0 && ++confirmations >= CONFIRM_ROTATIONS) {
                finishRun(now, step);
            }
            if (combat && armed()) {
                check.judged++;
                check.pass();
            }
            return;
        }
        if (calm) {
            // The camera is not driven by the mouse alone right now. Start over.
            mouseRotations = 0;
            dropRun();
            return;
        }
        // Not plainly mouse movement near a fight: a run waiting for confirmation is not over.
        confirmations = 0;
        // A smoothed camera makes changes under one step all the time while it speeds up or settles, and their
        // direction is mostly rounding: they say nothing about an aura either way.
        if (combat && Math.max(pitchClass, yawClass) == OFF && (Math.abs(pitch) >= step || Math.abs(yaw) >= step)) {
            if (runLength > 0 && packets - runStart >= MAX_RUN_TICKS) {
                // A fight that never pauses for plain mouse movement: judge what it holds so far.
                finishRun(now, step);
            }
            hold(yaw, pitch, yawRounding, Math.max(yawClass == OFF ? mouse.residual(yaw, 1) / step : 0.0D,
                    pitchClass == OFF ? mouse.residual(pitch, 1) / step : 0.0D));
        }
    }

    private int classify(double delta, double rounding) {
        if (delta == 0.0D || delta != delta) {
            return UNUSABLE;
        }
        double tolerance = mouse.tolerance(delta, rounding);
        if (mouse.residual(delta, 1) <= tolerance) {
            return ON;
        }
        return mouse.residual(delta, 2) <= tolerance || mouse.residual(delta, 3) <= tolerance ? AMBIGUOUS : OFF;
    }

    private boolean armed() {
        return mouse.known() && mouseRotations >= ARM_ROTATIONS;
    }

    private void dropRun() {
        runLength = 0;
        confirmations = 0;
    }

    /** Adds a rotation to the run. */
    private void hold(double yaw, double pitch, double yawRounding, double off) {
        if (runLength == 0) {
            runArmed = armed();
            runStart = packets;
            runValues = 0;
        }
        if (runYaw == null) {
            runYaw = new double[MAX_RUN_TICKS];
            runPitch = new double[MAX_RUN_TICKS];
            runYawRounding = new double[MAX_RUN_TICKS];
            runOff = new double[MAX_RUN_TICKS];
            stepValues = new double[2 * MAX_RUN_TICKS];
            stepRounding = new double[2 * MAX_RUN_TICKS];
        }
        runYaw[runLength] = yaw;
        runPitch[runLength] = pitch;
        runYawRounding[runLength] = yawRounding;
        runOff[runLength++] = off;
        runValues += (stepValue(pitch, MouseStep.PITCH_TOLERANCE) ? 1 : 0) + (stepValue(yaw, yawRounding) ? 1 : 0);
    }

    private void finishRun(AimTick now, double step) {
        int n = runLength;
        dropRun();
        CheckSettings s = check.settings();
        if (!runArmed || !s.enabled || runValues < MIN_RUN_VALUES) {
            return;
        }
        if (smooth(n) || otherStep(n)) {
            // A smoothed camera, or a mouse at another sensitivity: not the mouse this check knows.
            mouseRotations = 0;
            return;
        }
        int off = 0;
        double sum = 0.0D;
        int example = 0;
        for (int i = 0; i < n; i++) {
            if (runOff[i] > s.margin) {
                off++;
                sum += runOff[i];
                example = runOff[i] > runOff[example] ? i : example;
            }
        }
        check.judged += off;
        if (off == 0) {
            return;
        }
        double mean = sum / off;
        check.fail(now.player, mean, String.format(
                "%d combat rotations not whole mouse steps, %.2f of a step off on average (largest: pitch %s, yaw %s;"
                        + " step %.5f, sensitivity ~%d%%)",
                off, mean, angle(runPitch[example]), angle(runYaw[example]), step, sensitivityPercent(step)));
    }

    /**
     * A smoothed camera glides: every tick it turns by the filtered mouse movement times the part of the tick its
     * frames covered, so the size of the change jumps with the frame timing but its direction keeps changing slowly.
     * Aura snaps jump towards the target and back. True if at least half of the consecutive changes of the run keep
     * their direction (in simulation at least 60 % of a smoothed run's, at most 44 % of an aura's).
     */
    private boolean smooth(int n) {
        int gliding = 0;
        for (int i = 1; i < n; i++) {
            gliding += glides(i) ? 1 : 0;
        }
        return n >= SMOOTH_MIN_RUN && gliding * 2 >= n - 1;
    }

    /** True if change {@code i} of the run keeps the direction of the one before, on the axes both have. */
    private boolean glides(int i) {
        double yaw0 = runYaw[i - 1];
        double yaw1 = runYaw[i];
        double pitch0 = runPitch[i - 1];
        double pitch1 = runPitch[i];
        if (Double.isNaN(yaw0 * yaw1)) {
            yaw0 = 0.0D;
            yaw1 = 0.0D;
        }
        if (Double.isNaN(pitch0 * pitch1)) {
            pitch0 = 0.0D;
            pitch1 = 0.0D;
        }
        double norm0 = yaw0 * yaw0 + pitch0 * pitch0;
        double norm1 = yaw1 * yaw1 + pitch1 * pitch1;
        return norm0 == 0.0D || norm1 == 0.0D
                || yaw0 * yaw1 + pitch0 * pitch1 >= GLIDE_COS * Math.sqrt(norm0 * norm1);
    }

    /**
     * A change that tells something about a step: usable and farther from zero than its rounding (a mouse that moved
     * there and back within the tick leaves a residue of a few ulps).
     */
    private static boolean stepValue(double delta, double rounding) {
        return Math.abs(delta) > rounding;
    }

    /**
     * True if every telling change of the run is a whole number of steps of one other sensitivity, or of a fraction of
     * the player's own too small to be one: a spyglass (1.17+) turns by an eighth of the step, zooms that scale the
     * mouse by a fourth or less.
     */
    private boolean otherStep(int n) {
        int m = 0;
        for (int i = 0; i < n; i++) {
            if (stepValue(runPitch[i], MouseStep.PITCH_TOLERANCE)) {
                stepValues[m] = Math.abs(runPitch[i]);
                stepRounding[m++] = MouseStep.PITCH_TOLERANCE;
            }
            if (stepValue(runYaw[i], runYawRounding[i])) {
                stepValues[m] = Math.abs(runYaw[i]);
                stepRounding[m++] = runYawRounding[i];
            }
        }
        if (MouseStep.commonStep(stepValues, stepRounding, m)) {
            return true;
        }
        for (int divisor = 4; divisor <= MAX_ZOOM; divisor++) {
            if (mouse.step() / divisor < MouseStep.MIN_STEP && fractions(m, divisor)) {
                return true;
            }
        }
        return false;
    }

    private boolean fractions(int m, int divisor) {
        for (int i = 0; i < m; i++) {
            if (mouse.residual(stepValues[i], divisor) > mouse.tolerance(stepValues[i], stepRounding[i])) {
                return false;
            }
        }
        return true;
    }

    private static String angle(double d) {
        return Double.isNaN(d) ? "-" : String.format("%+.4f", d);
    }

    /** The options screen shows sensitivity as 0-200 %; the step is {@code 0.15 * 8 * (s * 0.6 + 0.2)^3}. */
    private static int sensitivityPercent(double step) {
        return (int) Math.round((Math.cbrt(step / 1.2D) - 0.2D) / 0.6D * 200.0D);
    }

    /** The mouse step in degrees, or 0 while unknown. */
    double step() {
        return mouse.step();
    }
}
