package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.MouseStep;

/**
 * KillAuraD, second rule: the pitch turned by whole mouse steps and the yaw, in the same tick, did not. The game turns
 * both axes by the same step ({@link MouseStep}), and whatever else moves a camera (cinematic camera, a zoom, another
 * sensitivity) changes both, so an aim assist that turns only the yaw shows itself without an attack or a calm
 * baseline. See {@code docs/checks/killaura.md}.
 *
 * <p>The step is learnt from every pitch change, in fights too. Of the last {@value #WINDOW} ticks that turned the
 * pitch by {@value #MIN_PITCH_STEPS} steps or more, {@value #LIMIT} with such a yaw fail, unless more than
 * {@value #MAX_PITCH_OFF} have a pitch that is no whole step either (the step is wrong, or the camera is smoothed) or
 * the yaw has a step of its own (a separate sensitivity per axis).
 */
final class YawStepCheck {

    static final int WINDOW = 100;
    static final int LIMIT = 5;
    static final int MAX_PITCH_OFF = 2;
    static final double MIN_PITCH_STEPS = 2.0D;
    /** A yaw nearer than this to a whole, half or third step (in steps) is rounding or a wrong estimate. */
    static final double MIN_OFF = 0.1D;

    /** Of a tick with a whole yaw: an assist that steps in now and then leaves dozens of them between its own. */
    static final double PASS_WEIGHT = 0.1D;

    private static final byte ON = 0;
    private static final byte YAW_OFF = 1;
    private static final byte PITCH_OFF = 2;

    private final SubCheck check;
    private final MouseStep mouse = new MouseStep();
    private int stepChanges;

    /** The last ticks judged: what each was, its yaw turn (0 if it tells nothing) and that turn's rounding. */
    private final byte[] kinds = new byte[WINDOW];
    private final double[] yaws = new double[WINDOW];
    private final double[] roundings = new double[WINDOW];
    private int size;
    private int next;
    private int yawOff;
    private int pitchOff;
    // Scratch for ownStep, allocated with the first use.
    private double[] stepValues;
    private double[] stepRoundings;

    YawStepCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick t) {
        if (!check.settings().enabled || !t.turned()) {
            return;
        }
        double pitch = Math.abs(t.pitchTurn);
        double guard = 90.0D - RotationCheck.CLAMP_GUARD;
        if (pitch <= 2.0D * MouseStep.PITCH_TOLERANCE || Math.abs(t.pitch) >= guard
                || Math.abs(t.before().pitch) >= guard) {
            return;
        }
        boolean whole = mouse.known() && whole(pitch);
        mouse.add(pitch);
        if (!whole) {
            // A step that explains the pitch needs no new fit.
            mouse.update();
        }
        if (!mouse.known()) {
            return;
        }
        if (mouse.changes() != stepChanges) {
            stepChanges = mouse.changes();
            clear();
            return;
        }
        if (pitch >= (MIN_PITCH_STEPS - 0.5D) * mouse.step()) {
            judge(t, whole);
        }
    }

    private boolean whole(double pitch) {
        return mouse.residual(pitch, 1) <= mouse.tolerance(pitch, MouseStep.PITCH_TOLERANCE);
    }

    private void judge(AimTick t, boolean pitchWhole) {
        double step = mouse.step();
        // As the client counted it: wrapped into half a circle, a wider flick would be no whole number of steps.
        double turn = (double) t.yaw - (double) t.before().yaw;
        double yaw = Math.abs(turn);
        double rounding = Math.max(MouseStep.PITCH_TOLERANCE, MouseStep.YAW_TOLERANCE_ULPS
                * Math.ulp(Math.max(Math.abs(t.before().yaw), Math.abs(t.yaw))));
        boolean usable = yaw >= step && rounding < step / 8.0D;
        if (!pitchWhole) {
            push(PITCH_OFF, 0.0D, 0.0D);
            return;
        }
        if (!usable) {
            return;
        }
        double tolerance = Math.max(MIN_OFF * step, mouse.tolerance(yaw, rounding));
        boolean off = mouse.residual(yaw, 1) > tolerance && mouse.residual(yaw, 2) > tolerance
                && mouse.residual(yaw, 3) > tolerance;
        push(off ? YAW_OFF : ON, yaw, rounding);
        check.judged++;
        if (!off) {
            check.passWeighted(check.settings(), PASS_WEIGHT);
        } else if (yawOff >= LIMIT && pitchOff <= MAX_PITCH_OFF) {
            if (!ownStep()) {
                check.fail(t.player, mouse.residual(yaw, 1) / step, String.format(
                        "yaw not whole mouse steps in %d of %d ticks while the pitch was (last: yaw %+.4f, pitch %+.4f;"
                                + " step %.5f)", yawOff, size, turn, t.pitchTurn, step));
            }
            clear();
        }
    }

    private void push(byte kind, double yaw, double rounding) {
        if (size == WINDOW) {
            count(kinds[next], -1);
        } else {
            size++;
        }
        kinds[next] = kind;
        yaws[next] = yaw;
        roundings[next] = rounding;
        count(kind, 1);
        next = (next + 1) % WINDOW;
    }

    private void count(byte kind, int by) {
        yawOff += kind == YAW_OFF ? by : 0;
        pitchOff += kind == PITCH_OFF ? by : 0;
    }

    private void clear() {
        size = 0;
        next = 0;
        yawOff = 0;
        pitchOff = 0;
    }

    /** True if every yaw turn of the window is a whole number of steps of one other size. */
    private boolean ownStep() {
        if (stepValues == null) {
            stepValues = new double[WINDOW];
            stepRoundings = new double[WINDOW];
        }
        int n = 0;
        double rounding = 0.0D;
        for (int i = 0; i < size; i++) {
            if (kinds[i] != PITCH_OFF) {
                stepValues[n] = yaws[i];
                stepRoundings[n++] = roundings[i];
                rounding = Math.max(rounding, roundings[i]);
            }
        }
        return MouseStep.commonStep(stepValues, stepRoundings, n, Math.max(MouseStep.MIN_STEP, 8.0D * rounding));
    }
}
