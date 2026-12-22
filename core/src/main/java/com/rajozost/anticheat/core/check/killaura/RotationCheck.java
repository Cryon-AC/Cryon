package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;

/**
 * KillAuraD: rotations in combat that are not whole mouse steps ({@link MouseStep}) while the player's other rotations
 * are. An aura that computes angles towards its target sends arbitrary floats; a mouse can only turn by whole steps.
 *
 * <h2>When a rotation fails</h2>
 * Each tick's rotation change is classified against the player's step: whole steps (mouse), or not. Rotations of a
 * tick with an attack within {@value #CONTEXT_TICKS} ticks before or after are "combat"; rotations with no attack
 * within {@value #CALM_TICKS} ticks are "calm". Calm rotations that are not whole steps mean the camera is not driven
 * by the mouse alone right now (cinematic camera, OptiFine zoom, a sensitivity change, or an aura aiming before it
 * attacks): the check disarms until {@value #ARM_ROTATIONS} whole-step rotations were seen again. Combat rotations
 * that are not whole steps are held as a run; rotations between the two (pauses in a fight) neither join nor end it.
 * Changes smaller than one step on every axis stay out of runs (a smoothed camera makes them constantly while it
 * speeds up or settles, and their direction is mostly rounding).
 * The run is judged only once {@value #CONFIRM_ROTATIONS} whole-step rotations in a row followed it, so it is bounded
 * on both sides by plain mouse movement and contains no calm non-mouse rotation; a lone rotation that is a whole
 * number of steps by chance cannot end it. It is then dropped, not failed, if it is too short to tell
 * ({@value #MIN_RUN_VALUES} angle changes), glides like a smoothed camera, or is made of whole steps of another
 * sensitivity (a zoom that scales the mouse). A run that crosses a server-set rotation, a span that is not judged
 * (spectator mode, or the camera on another entity) or a change of the estimated step is dropped too. A fight that goes on for {@value #MAX_RUN_TICKS} ticks without plain mouse
 * movement is judged at that point. A judged run is one failure, however many rotations it holds; passes are the
 * whole-step combat rotations while armed.
 *
 * <p>Pitch is the main axis: it is clamped to +-90 degrees, so float rounding stays tiny. Yaw is used only while its
 * magnitude keeps rounding well below a step. Pitch within {@value #CLAMP_GUARD} degrees of the clamp is not used (a
 * frame inside the tick may have been clamped), and the tick of a server rotation
 * ({@link PlayerContext#rotationForcedThisTick()}) and spans that are not judged are not used.
 *
 * <p>Auras that round their rotations to the player's own mouse step ("GCD fix") pass this check by construction, and
 * auras that turn smoothly towards their target look like a smoothed camera.
 */
final class RotationCheck {

    static final int CONTEXT_TICKS = 2;
    /** Rotations with no attack within this many ticks are calm. */
    static final int CALM_TICKS = 20;
    static final int ARM_ROTATIONS = 10;
    /** Whole-step rotations in a row needed after a run before it is judged. */
    static final int CONFIRM_ROTATIONS = 4;
    /** Usable angle changes a run needs before it is judged: enough to rule out the steps of another sensitivity. */
    static final int MIN_RUN_VALUES = 6;
    /** A run is judged once it spans this many ticks, even if the fight goes on. */
    static final int MAX_RUN_TICKS = 200;
    /** Runs at least this long whose changes keep their direction are taken for a smoothed camera. */
    static final int SMOOTH_MIN_RUN = 3;
    /** Pitch closer than this to +-90 degrees is not used. */
    static final double CLAMP_GUARD = 15.0D;
    /** Two consecutive changes of a run glide when the angle between them is below this. */
    private static final double GLIDE_COS = Math.cos(Math.toRadians(35.0D));

    private static final int LINE = 2 * CALM_TICKS + 2;
    private static final int KIND_SKIP = 0;
    private static final int KIND_DELTA = 1;

    private final SubCheck check = new SubCheck(CheckType.KILLAURA_D);
    private final SubCheck shift = new SubCheck(CheckType.AIM_G);
    private final MouseStep mouse = new MouseStep();
    /** The exact sensitivity (C3/F8) and AimK, which judges the floats of every turn against it. */
    private final MouseFloat mouseFloat = new MouseFloat();
    private final GcdFixCheck gcdFix = new GcdFixCheck();
    /**
     * AimG: the step of the pitch changes near fights (an attack within {@value #CALM_TICKS} ticks), learnt apart from
     * the calm one. A mouse keeps its sensitivity in a fight; an aim assist that rounds its own turns to a mouse step
     * of another sensitivity ("GCD fix" with a wrong or fixed sensitivity) moves the fight's step, and only there.
     */
    private MouseStep combatMouse = new MouseStep();
    private int combatFits;
    private long judgedShifts;

    private boolean havePrev;
    private float prevYaw;
    private float prevPitch;

    // Tick records waiting until their context (attacks CALM_TICKS later) is known. Indexed by tick % LINE.
    private long tick;
    private final int[] kind = new int[LINE];
    private final boolean[] attack = new boolean[LINE];
    /**
     * Ticks the client may have run without a flying packet before each one, summed from the first
     * ({@link PlayerContext#tickGap}; always 0 for a client that ends every tick with one): the most ticks between two
     * records is their distance plus the difference of these.
     */
    private final long[] gaps = new long[LINE];
    private long gapSum;
    private final float[] fromYaw = new float[LINE];
    private final float[] fromPitch = new float[LINE];
    private final float[] toYaw = new float[LINE];
    private final float[] toPitch = new float[LINE];

    private int mouseRotations;
    private long judgedRotations;
    private long failedRotations;
    private int stepChanges;

    // Combat rotations that were not whole steps, waiting for CONFIRM_ROTATIONS mouse rotations in a row.
    private int runLength;
    private int runValues;
    private boolean runArmed;
    private long runStart;
    private int confirmations;
    // Grown on demand up to MAX_RUN_TICKS; most players never fill the first block.
    private double[] runYaw = new double[64];
    private double[] runPitch = new double[64];
    private double[] runYawRounding = new double[64];
    private double[] runOff = new double[64];
    // Scratch for otherStep (grown with the runs, at most 2 * MAX_RUN_TICKS).
    private double[] stepValues = new double[128];
    private double[] stepRounding = new double[128];
    private double[] sortValues = new double[128];
    private double[] sortRounding = new double[128];

    /**
     * {@code unknown}: the span since the previous flying packet is not judged (spectator mode, or the camera on
     * another entity, see {@link KillAuraChecks}). {@code gap}: the most ticks beyond one that span may hold
     * ({@link PlayerContext#tickGap}). Its turn is still one tick's: a tick without a flying packet did not turn.
     */
    void onTick(PlayerContext player, CheckConfig cfg, ViolationSink sink, boolean attacked, boolean unknown,
                boolean forced, int gap) {
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        int slot = (int) (tick % LINE);
        attack[slot] = attacked;
        gapSum += gap;
        gaps[slot] = gapSum;
        if (!havePrev || forced || unknown || !player.self().hasLook()) {
            kind[slot] = KIND_SKIP;
        } else {
            kind[slot] = KIND_DELTA;
            fromYaw[slot] = prevYaw;
            fromPitch[slot] = prevPitch;
            toYaw[slot] = yaw;
            toPitch[slot] = pitch;
        }
        havePrev = player.self().hasLook();
        prevYaw = yaw;
        prevPitch = pitch;

        long judged = tick - CALM_TICKS;
        tick++;
        if (judged >= 0) {
            judge(player, cfg, sink, judged);
        }
    }

    private void judge(PlayerContext player, CheckConfig cfg, ViolationSink sink, long t) {
        int slot = (int) (t % LINE);
        if (kind[slot] == KIND_SKIP) {
            // A server rotation, a span that is not judged or a missing rotation: nothing before it can be bounded.
            dropRun();
            return;
        }
        double dYaw = (double) toYaw[slot] - (double) fromYaw[slot];
        double dPitch = (double) toPitch[slot] - (double) fromPitch[slot];
        if (dYaw == 0.0D && dPitch == 0.0D) {
            return;
        }
        boolean combat = false;
        boolean calm = true;
        boolean before = false;
        boolean after = false;
        for (long u = Math.max(0L, t - CALM_TICKS); u <= t + CALM_TICKS; u++) {
            if (attack[(int) (u % LINE)]) {
                // Records are at least a tick apart, so calm holds in ticks too; combat and between only where the
                // most ticks the records may be apart are within them (a tick-skipping client, PlayerContext.tickGap).
                calm = false;
                long d = u - t;
                long most = Math.abs(d) + Math.abs(gaps[(int) (u % LINE)] - gaps[slot]);
                combat |= most <= CONTEXT_TICKS;
                before |= d <= 0L && most <= OneFrameCheck.BETWEEN_TICKS;
                after |= d >= 0L && most <= OneFrameCheck.BETWEEN_TICKS;
            }
        }
        boolean between = before && after;
        boolean pitchFine = Math.abs(fromPitch[slot]) < 90.0D - CLAMP_GUARD
                && Math.abs(toPitch[slot]) < 90.0D - CLAMP_GUARD;
        boolean pitchUsable = pitchFine && dPitch != 0.0D;
        if (Protocols.sliderSensitivity(player.protocol())) {
            // The exact sensitivity and the float of one frame (AimK, AimL) are 1.8.9's arithmetic, which 1.9-1.12.2
            // share; 1.13+ turn with a free double sensitivity (Protocols.mouseTurn): AimL by the step below.
            if (calm && pitchFine && Math.abs(dPitch) > MouseFloat.MIN_SAMPLE) {
                mouseFloat.calmPitch(fromPitch[slot], toPitch[slot]);
            }
            CheckSettings fix = cfg.get(CheckType.AIM_K);
            CheckSettings frames = cfg.get(CheckType.AIM_L);
            if (pitchFine) {
                gcdFix.turn(player, fix, frames, sink, mouseFloat, fromPitch[slot], toPitch[slot], true, calm,
                        between);
            }
            gcdFix.turn(player, fix, frames, sink, mouseFloat, fromYaw[slot], toYaw[slot], false, calm, between);
        }
        if (calm && pitchUsable && Math.abs(dPitch) > 2.0D * MouseStep.PITCH_TOLERANCE) {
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
            // Rare (a sensitivity change): the fight's step is learnt again against the new calm one.
            combatMouse = new MouseStep();
            combatFits = 0;
        }
        if (!Protocols.sliderSensitivity(player.protocol())) {
            CheckSettings frames = cfg.get(CheckType.AIM_L);
            if (pitchFine) {
                gcdFix.oneFrame().turnAtOnce(player, frames, sink, mouse, fromPitch[slot], toPitch[slot], calm, between);
            }
            gcdFix.oneFrame().turnAtOnce(player, frames, sink, mouse, fromYaw[slot], toYaw[slot], calm, between);
        }
        if (!calm && pitchUsable && Math.abs(dPitch) > 2.0D * MouseStep.PITCH_TOLERANCE) {
            combatMouse.add(Math.abs(dPitch));
            combatMouse.update();
            if (combatMouse.fits() != combatFits) {
                combatFits = combatMouse.fits();
                judgeShift(player, cfg.get(CheckType.AIM_G), sink);
            }
        }
        double step = mouse.step();
        double yawRounding = Math.max(MouseStep.PITCH_TOLERANCE, MouseStep.YAW_TOLERANCE_ULPS
                * Math.ulp(Math.max(Math.abs(fromYaw[slot]), Math.abs(toYaw[slot]))));
        boolean yawFine = yawRounding < step / 8.0D;
        boolean yawUsable = yawFine && dYaw != 0.0D;

        int pitchClass = pitchUsable ? classify(dPitch, MouseStep.PITCH_TOLERANCE) : UNUSABLE;
        int yawClass = yawUsable ? classify(dYaw, yawRounding) : UNUSABLE;
        if (pitchClass == UNUSABLE && yawClass == UNUSABLE) {
            return;
        }
        boolean off = pitchClass == OFF || yawClass == OFF;
        boolean on = !off && pitchClass != AMBIGUOUS && yawClass != AMBIGUOUS;
        CheckSettings s = cfg.get(CheckType.KILLAURA_D);

        if (on) {
            mouseRotations++;
            if (runLength > 0 && ++confirmations >= CONFIRM_ROTATIONS) {
                finishRun(player, s, sink, step);
            }
            if (combat && armed()) {
                judgedRotations++;
                if (s.enabled) {
                    check.pass(s);
                }
            }
            return;
        }
        if (calm) {
            // Calm and not a mouse step: the camera is not driven by the mouse alone right now. Start over.
            mouseRotations = 0;
            dropRun();
            return;
        }
        // Not plainly mouse movement near a fight: a run waiting for confirmation is not over.
        confirmations = 0;
        boolean large = (pitchUsable && Math.abs(dPitch) >= step) || (yawUsable && Math.abs(dYaw) >= step);
        if (!combat || !off || !large) {
            // A pause in the fight, a whole number of half or third steps, or a change smaller than one step on every
            // axis. No mouse makes the last, but a smoothed camera makes it all the time while it speeds up or
            // settles, and its direction is mostly rounding: it says nothing about an aura either way.
            return;
        }
        if (runLength > 0 && t - runStart >= MAX_RUN_TICKS) {
            // A fight that never pauses for plain mouse movement: judge what it holds so far and go on with a new run.
            finishRun(player, s, sink, step);
        }
        if (runLength == 0) {
            runArmed = armed();
            runStart = t;
            runValues = 0;
        }
        if (runLength == runYaw.length) {
            int size = Math.min(MAX_RUN_TICKS, 2 * runLength);
            runYaw = Arrays.copyOf(runYaw, size);
            runPitch = Arrays.copyOf(runPitch, size);
            runYawRounding = Arrays.copyOf(runYawRounding, size);
            runOff = Arrays.copyOf(runOff, size);
        }
        runYaw[runLength] = yawFine ? dYaw : Double.NaN;
        runPitch[runLength] = pitchFine ? dPitch : Double.NaN;
        runYawRounding[runLength] = yawRounding;
        double offBy = 0.0D;
        if (pitchClass == OFF) {
            offBy = mouse.residual(dPitch, 1) / step;
        }
        if (yawClass == OFF) {
            offBy = Math.max(offBy, mouse.residual(dYaw, 1) / step);
        }
        runOff[runLength] = offBy;
        runValues += (stepValue(runPitch[runLength], MouseStep.PITCH_TOLERANCE) ? 1 : 0)
                + (stepValue(runYaw[runLength], yawRounding) ? 1 : 0);
        runLength++;
    }

    private static final int UNUSABLE = 0;
    private static final int ON = 1;
    private static final int AMBIGUOUS = 2;
    private static final int OFF = 3;

    /**
     * Whole steps, not whole steps, or ambiguous: a whole number of half or third steps, which a wrong estimate (twice
     * or three times the real step) would also produce, so it never counts as failed.
     */
    private int classify(double delta, double rounding) {
        double tolerance = mouse.tolerance(delta, rounding);
        if (mouse.residual(delta, 1) <= tolerance) {
            return ON;
        }
        if (mouse.residual(delta, 2) <= tolerance || mouse.residual(delta, 3) <= tolerance) {
            return AMBIGUOUS;
        }
        return OFF;
    }

    private boolean armed() {
        return mouse.known() && mouseRotations >= ARM_ROTATIONS;
    }

    private void dropRun() {
        runLength = 0;
        confirmations = 0;
    }

    private void finishRun(PlayerContext player, CheckSettings s, ViolationSink sink, double step) {
        int n = runLength;
        dropRun();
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
        int example = -1;
        for (int i = 0; i < n; i++) {
            if (runOff[i] > s.margin) {
                off++;
                sum += runOff[i];
                if (example < 0 || runOff[i] > runOff[example]) {
                    example = i;
                }
            }
        }
        judgedRotations += off;
        if (off == 0) {
            return;
        }
        failedRotations += off;
        double mean = sum / off;
        check.fail(player, s, sink, mean, String.format(
                "%d combat rotations not whole mouse steps, %.2f of a step off on average (largest: pitch %s, yaw %s;"
                        + " step %.5f, sensitivity ~%d%%)",
                off, mean, angle(runPitch[example]), angle(runYaw[example]), step, sensitivityPercent(step)));
    }

    /**
     * A smoothed camera (cinematic or zoom) glides: every tick it turns by the filtered mouse movement times the part
     * of the tick its frames covered, so the size of the change jumps with the frame timing but its direction keeps
     * changing slowly. Aura snaps jump towards the target and back. True if at least half of the consecutive changes
     * of the run keep their direction (in simulation smoothed runs keep it in at least 60 % of them, aura runs in at
     * most 44 %).
     */
    private boolean smooth(int n) {
        if (n < SMOOTH_MIN_RUN) {
            return false;
        }
        int gliding = 0;
        for (int i = 1; i < n; i++) {
            if (glides(runYaw[i - 1], runPitch[i - 1], runYaw[i], runPitch[i])) {
                gliding++;
            }
        }
        return gliding * 2 >= n - 1;
    }

    private static boolean glides(double yaw0, double pitch0, double yaw1, double pitch1) {
        double dot = 0.0D;
        double norm0 = 0.0D;
        double norm1 = 0.0D;
        if (!Double.isNaN(yaw0) && !Double.isNaN(yaw1)) {
            dot += yaw0 * yaw1;
            norm0 += yaw0 * yaw0;
            norm1 += yaw1 * yaw1;
        }
        if (!Double.isNaN(pitch0) && !Double.isNaN(pitch1)) {
            dot += pitch0 * pitch1;
            norm0 += pitch0 * pitch0;
            norm1 += pitch1 * pitch1;
        }
        if (norm0 == 0.0D || norm1 == 0.0D) {
            return true;
        }
        return dot >= GLIDE_COS * Math.sqrt(norm0 * norm1);
    }

    /**
     * A change that tells something about a step: usable and farther from zero than its rounding (a mouse that moved
     * there and back within the tick leaves a residue of a few ulps).
     */
    private static boolean stepValue(double delta, double rounding) {
        return !Double.isNaN(delta) && Math.abs(delta) > rounding;
    }

    /** True if every telling change of the run is a whole number of steps of one other sensitivity. */
    private boolean otherStep(int n) {
        if (stepValues.length < runValues) {
            stepValues = new double[Math.max(runValues, 2 * stepValues.length)];
            stepRounding = new double[stepValues.length];
            sortValues = new double[stepValues.length];
            sortRounding = new double[stepValues.length];
        }
        double[] values = stepValues;
        double[] rounding = stepRounding;
        int m = 0;
        for (int i = 0; i < n && m < runValues; i++) {
            if (stepValue(runPitch[i], MouseStep.PITCH_TOLERANCE)) {
                values[m] = Math.abs(runPitch[i]);
                rounding[m++] = MouseStep.PITCH_TOLERANCE;
            }
            if (stepValue(runYaw[i], runYawRounding[i]) && m < runValues) {
                values[m] = Math.abs(runYaw[i]);
                rounding[m++] = runYawRounding[i];
            }
        }
        return MouseStep.commonStep(values, rounding, m, sortValues, sortRounding);
    }

    /**
     * AimG: the step learnt near fights against the calm one. Equal, or a whole multiple, within the pitch rounding
     * (or the calm estimate's error) passes; a whole fraction (calm / 2, / 3, ...) is not judged; anything else fails. The estimate picks the largest step that 95 % of the last 32 samples are
     * whole multiples of, so a mouse that kept its sensitivity gives the same step in both.
     */
    private void judgeShift(PlayerContext player, CheckSettings s, ViolationSink sink) {
        if (!s.enabled) {
            return;
        }
        judgedShifts++;
        double calmStep = mouse.step();
        double fightStep = combatMouse.step();
        // A whole multiple of the calm step is the same mouse (the fight's window held no one-step change); only a
        // step the calm mouse cannot make, smaller or between multiples, is another sensitivity.
        double k = Math.max(1.0D, Math.rint(fightStep / calmStep));
        double tolerance = k * (MouseStep.PITCH_TOLERANCE + s.margin * calmStep);
        if (Math.abs(fightStep - k * calmStep) <= tolerance) {
            shift.pass(s);
            return;
        }
        // The calm step a whole multiple (2+) of the fight's: the estimate fell to a fraction of the same mouse's step
        // because odd changes (a zoom or cinematic camera's glide) were in the fight's window. No evidence either way.
        double n = Math.rint(calmStep / fightStep);
        if (n >= 2.0D && Math.abs(calmStep - n * fightStep) <= n * MouseStep.PITCH_TOLERANCE + s.margin * calmStep) {
            return;
        }
        shift.fail(player, s, sink, Math.abs(fightStep - calmStep) / calmStep, String.format(
                "mouse step in fights %.5f (sensitivity ~%d%%) vs %.5f (~%d%%) outside them",
                fightStep, sensitivityPercent(fightStep), calmStep, sensitivityPercent(calmStep)));
    }

    private static String angle(double d) {
        return Double.isNaN(d) ? "-" : String.format("%+.4f", d);
    }

    /** The options screen shows sensitivity as 0-200 %; the step is {@code 0.15 * 8 * (s * 0.6 + 0.2)^3}. */
    static int sensitivityPercent(double step) {
        double f = Math.cbrt(step / 1.2D);
        return (int) Math.round((f - 0.2D) / 0.6D * 200.0D);
    }

    SubCheck check() {
        return check;
    }

    SubCheck shiftCheck() {
        return shift;
    }

    /** AimK. */
    SubCheck gcdFixCheck() {
        return gcdFix.check();
    }

    /** AimK: windows of telling fight turns judged. */
    long judgedGcdFix() {
        return gcdFix.judged();
    }

    /** AimL. */
    SubCheck oneFrameCheck() {
        return gcdFix.oneFrame().check();
    }

    /** AimL: off-frame fight turns that passed plus runs that failed. */
    long judgedOneFrame() {
        return gcdFix.oneFrame().judged();
    }

    /** AimL: longest run of fight turns on the one-frame float (research). */
    int longestOneFrameRun() {
        return gcdFix.oneFrame().longest();
    }

    /** F8: the player's exact sensitivity (1.13+: the mouse step) and how the floats of their calm turns were made. */
    String floatProfile(int protocol) {
        return Protocols.sliderSensitivity(protocol) ? gcdFix.profile(mouseFloat) : mouse.known()
                ? String.format("mouse step %.5f deg, ", mouse.step()) + gcdFix.oneFrame().describe()
                : "mouse step not found yet";
    }

    /** AimG: fits of the fight's step compared with the calm step. */
    long judgedShifts() {
        return judgedShifts;
    }

    /** Combat rotations judged: whole-step ones while armed, and the not-whole-step ones of judged runs. */
    long judgedRotations() {
        return judgedRotations;
    }

    /** Combat rotations in failed runs (each failed run is one failure of the check). */
    long failedRotations() {
        return failedRotations;
    }

    double step() {
        return mouse.step();
    }
}
