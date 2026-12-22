package com.rajozost.anticheat.core.sim;

import java.util.Random;

/**
 * A human hand on the mouse in a fight, fitted to the legit corpus ({@code docs/HUMAN-MODEL.md}): what a player does
 * with the target's direction, frame by frame, as whole mouse counts.
 * <ul>
 *   <li>Perception: the hand sees the target's direction {@link Skill#delayMs} late and extrapolates its turn rate over
 *       that delay by {@link Skill#prediction}.</li>
 *   <li>Aim point: the player aims at a point that wanders over the body (Ornstein-Uhlenbeck,
 *       {@link Skill#offsetSdDeg}, {@link Skill#offsetTauMs}), {@link Skill#pitchBiasDeg} above or below its
 *       middle.</li>
 *   <li>Submovements (intermittent control): when the error against where the movements under way will end is above
 *       {@link Skill#deadZoneDeg} and the last movement started at least {@link Skill#refractoryMs} (0.6-1.4 x) ago,
 *       the hand starts a minimum-jerk movement of {@link Skill#gain} times the error (pitch: times
 *       {@link Skill#pitchGain}), with signal-dependent motor noise ({@link Skill#motorNoise} of the movement) and a
 *       constant part ({@link Skill#aimNoiseDeg}); it lasts {@link Skill#moveMs} x (0.6 + 0.5 log2(1 + amplitude / 2
 *       deg)) x 0.8-1.2 (Fitts). Movements overlap (up to 4). Between movements the hand rests: a turn under one mouse
 *       count sends no rotation.</li>
 *   <li>Arm: follows the commanded position with a first-order lag of {@link Skill#inertiaMs}; with the overlapping
 *       movements this carries each tick's turn into the next, as AimM measures players doing.</li>
 *   <li>Tremor and drift: {@link Skill#tremorCounts} counts (standard deviation) oscillating around the arm (15 ms),
 *       mostly lost to the whole counts; {@link Skill#driftCounts} counts per frame of random walk, which the next
 *       movement corrects.</li>
 *   <li>Glances: {@link Skill#glancesPerSecond} times a second the player looks 20-90 deg away for 150-550 ms.</li>
 * </ul>
 * The hand keeps its own continuous position and sends the whole counts it crossed, so the rotation is
 * {@code counts x step} exactly as {@code EntityRenderer} turns it (the generator applies the counts). Not thread-safe.
 */
public final class HumanHand {

    /**
     * One player's hand. Values fitted per legit corpus trace ({@code HumanFitTool}) to the per-tick rotation
     * statistics and AimM's controller fit of that trace's fights; motor noise at least 5 % of a movement.
     */
    public static final class Skill {
        /** Corpus trace the values were fitted to. */
        public final String trace;
        /** Mouse sensitivity of that player (from the smallest turns of the trace, 0-1 as in the options). */
        public final float sensitivity;
        public final double delayMs;
        public final double prediction;
        public final double gain;
        public final double deadZoneDeg;
        public final double refractoryMs;
        public final double motorNoise;
        public final double aimNoiseDeg;
        public final double offsetSdDeg;
        public final double offsetTauMs;
        public final double pitchGain;
        public final double glancesPerSecond;
        public final double tremorCounts;
        public final double moveMs;
        public final double pitchBiasDeg;
        public final double inertiaMs;
        public final double driftCounts;

        public Skill(String trace, float sensitivity, double delayMs, double prediction, double gain,
                     double deadZoneDeg, double refractoryMs, double motorNoise, double aimNoiseDeg,
                     double offsetSdDeg, double offsetTauMs, double pitchGain, double glancesPerSecond,
                     double tremorCounts, double moveMs, double pitchBiasDeg, double inertiaMs, double driftCounts) {
            this.trace = trace;
            this.sensitivity = sensitivity;
            this.delayMs = delayMs;
            this.prediction = prediction;
            this.gain = gain;
            this.deadZoneDeg = deadZoneDeg;
            this.refractoryMs = refractoryMs;
            this.motorNoise = motorNoise;
            this.aimNoiseDeg = aimNoiseDeg;
            this.offsetSdDeg = offsetSdDeg;
            this.offsetTauMs = offsetTauMs;
            this.pitchGain = pitchGain;
            this.glancesPerSecond = glancesPerSecond;
            this.tremorCounts = tremorCounts;
            this.moveMs = moveMs;
            this.pitchBiasDeg = pitchBiasDeg;
            this.inertiaMs = inertiaMs;
            this.driftCounts = driftCounts;
        }

        /** Degrees one mouse count turns at this sensitivity ({@code EntityRenderer}: 0.15 x 8 f^3, f = 0.6s + 0.2). */
        public double stepDeg() {
            float f = sensitivity * 0.6F + 0.2F;
            return 0.15D * f * f * f * 8.0D;
        }

        @Override
        public String toString() {
            return trace;
        }
    }

    /**
     * The hands of the legit corpus players, one per trace (fitted 2026-12-22, {@code docs/HUMAN-MODEL.md}). Arguments
     * in constructor order: sensitivity, delayMs, prediction, gain, deadZoneDeg, refractoryMs, motorNoise,
     * aimNoiseDeg, offsetSdDeg, offsetTauMs, pitchGain, glancesPerSecond, tremorCounts, moveMs, pitchBiasDeg,
     * inertiaMs, driftCounts.
     */
    public static final Skill[] CORPUS = {
            new Skill("legit-pvp-a-01", 0.406F, 77.2, 0.797, 1.09, 0.429, 58.3, 0.574, 0.384, 3.26, 2.22e+03, 0.200,
                    0.0222, 0.0, 94.6, 3.00, 0.00, 0.173),
            new Skill("legit-pvp-b-01", 0.211F, 118, 0.415, 1.07, 5.88, 30.0, 0.291, 0.00, 2.54, 2.39e+03, 0.469,
                    0.0861, 0.0, 74.0, -3.79, 6.27, 0.0886),
            new Skill("legit-player-02", 0.211F, 60.8, 0.183, 1.15, 7.78, 130, 0.282, 1.50, 4.16, 2.33e+03, 0.349,
                    0.145, 0.0, 78.8, -7.66, 0.00, 0.139),
            new Skill("legit-player-lag-340ms", 0.211F, 57.2, 0.462, 0.969, 6.28, 78.4, 0.529, 0.160, 1.55, 859, 0.233,
                    0.264, 0.00, 91.5, 2.58, 3.26, 0.151),
            new Skill("legit-player-lag150-330ms", 0.211F, 44.7, 0.639, 0.575, 5.82, 57.7, 0.282, 0.298, 2.44, 3.54e+03,
                    0.200, 0.145, 0.0, 77.2, 0.563, 28.4, 0.347),
            new Skill("legit-player-lag75-190ms", 0.211F, 60.8, 0.205, 0.917, 4.34, 76.6, 0.05, 0.658, 1.15, 3.46e+03,
                    0.510, 0.0760, 0.0, 43.9, 3.97, 83.5, 0.219),
            new Skill("legit-player-lag75-drop3", 0.211F, 102, 0.543, 1.13, 3.83, 232, 0.05, 0.780, 1.41, 1.92e+03,
                    0.398, 0.0245, 0.0, 100, 2.71, 14.1, 0.244),
            new Skill("legit-drop4-alfa", 0.211F, 47.9, 0.677, 0.869, 4.82, 135, 0.05, 0.0969, 4.71, 1.26e+03, 0.668,
                    0.0457, 0.0, 59.4, -7.45, 0.00, 0.123),
            new Skill("legit-drop4-delta002", 0.141F, 63.6, 1.00, 1.02, 0.300, 158, 0.211, 0.485, 3.90, 1.90e+03, 0.200,
                    0.0684, 0.0, 72.9, -2.29, 0.00, 0.264),
            new Skill("legit-lag75-alfa-02", 0.211F, 127, 1.00, 0.767, 3.23, 116, 0.255, 0.539, 3.46, 2.63e+03, 0.200,
                    0.301, 0.0, 40.5, 3.92, 2.12, 0.155),
            new Skill("legit-lag75-delta002-02", 0.141F, 149, 0.809, 0.714, 1.40, 96.9, 0.130, 0.431, 5.00, 2.40e+03,
                    0.243, 0.00135, 0.0, 39.7, -1.77, 5.89, 0.140),
            new Skill("keepsprint-slinky-trace6", 0.211F, 115, 0.967, 0.930, 5.24, 289, 0.230, 0.00, 5.00, 1.46e+03,
                    0.611, 0.0795, 0.0, 79.2, -0.642, 1.84, 0.0601),
            new Skill("velocity-LEGITCPS034", 0.437F, 84.9, 0.790, 1.27, 3.89, 129, 0.05, 0.717, 4.61, 1.77e+03, 0.432,
                    0.00620, 0.0, 57.3, 10.0, 0.00, 0.0136),
            new Skill("legit-highping-200ms-25min", 0.211F, 89.2, 0.163, 0.783, 3.59, 189, 0.196, 1.15, 0.500, 4.00e+03,
                    0.200, 0.00, 0.0, 31.6, -5.71, 142, 0.00),
    };

    /** Frames of target directions kept for the perception delay (at most ~0.5 s at 240 fps). */
    private static final int HISTORY = 128;
    /** Time constant of the tremor around the arm's position (physiological tremor, 8-12 Hz), ms. */
    private static final double TREMOR_MS = 15.0D;
    /** Most submovements under way at once. */
    private static final int MOVES = 4;

    private final Skill s;
    private final Random rnd;
    private final double[] histT = new double[HISTORY];
    private final double[] histYaw = new double[HISTORY];
    private final double[] histPitch = new double[HISTORY];
    private int histHead;
    private int histSize;

    /**
     * Commanded position (degrees, relative to the reset), the arm's, which follows it with its inertia, the tremor
     * around the arm, and the whole counts already sent.
     */
    private double planX;
    private double planY;
    private double armX;
    private double armY;
    private double tremorX;
    private double tremorY;
    private long sentX;
    private long sentY;
    private double baseYaw;
    private double basePitch;
    private boolean started;

    private double offX;
    private double offY;
    /** Submovements under way (they overlap when the next starts before the last ends), compact from 0. */
    private final double[] moveStart = new double[MOVES];
    private final double[] moveDuration = new double[MOVES];
    private final double[] moveX = new double[MOVES];
    private final double[] moveY = new double[MOVES];
    private final double[] moveDone = new double[MOVES];
    private int moves;
    private double nextMove;
    private double glanceUntil = -1.0D;
    private double glanceYaw;

    public HumanHand(Skill skill, Random rnd) {
        this.s = skill;
        this.rnd = rnd;
    }

    public Skill skill() {
        return s;
    }

    /** Forgets the target's past directions and any movement under way (a new fight, a teleport). */
    public void reset() {
        histSize = 0;
        started = false;
        moves = 0;
        glanceUntil = -1.0D;
    }

    /**
     * One rendered frame at {@code t} ms, {@code dt} ms after the last: the target's direction now (yaw unwrapped near
     * {@code yaw}, pitch in Minecraft's sign: down is positive) and the client's view. Writes this frame's whole mouse
     * counts to {@code counts} ({@code [0]}: right, turns the yaw up; {@code [1]}: Minecraft's mouse y, up turns the
     * pitch down), at {@code stepDeg} degrees per count.
     */
    public void frame(double t, double dt, double targetYaw, double targetPitch, float yaw, float pitch,
                      double stepDeg, int[] counts) {
        if (!started) {
            started = true;
            baseYaw = yaw;
            basePitch = pitch;
            planX = 0.0D;
            planY = 0.0D;
            armX = 0.0D;
            armY = 0.0D;
            tremorX = 0.0D;
            tremorY = 0.0D;
            sentX = 0L;
            sentY = 0L;
            offX = rnd.nextGaussian() * s.offsetSdDeg;
            offY = rnd.nextGaussian() * s.offsetSdDeg * 0.6D;
            nextMove = t;
        }
        // Keep the view the hand works from in step with the client's (a teleport or a server rotation moved it).
        double expectedYaw = baseYaw + sentX * stepDeg;
        double expectedPitch = basePitch + sentY * stepDeg;
        if (Math.abs(yaw - expectedYaw) > stepDeg * 4.0D || Math.abs(pitch - expectedPitch) > stepDeg * 4.0D) {
            baseYaw += yaw - expectedYaw;
            basePitch += pitch - expectedPitch;
        }
        remember(t, targetYaw, targetPitch);

        // What the hand sees: the direction delayMs ago, extrapolated over the delay.
        double seenAt = t - s.delayMs;
        double seenYaw = historyYaw(seenAt);
        double seenPitch = historyPitch(seenAt);
        double rateYaw = (seenYaw - historyYaw(seenAt - 50.0D)) / 50.0D;
        double ratePitch = (seenPitch - historyPitch(seenAt - 50.0D)) / 50.0D;

        double a = dt / s.offsetTauMs;
        double spread = Math.sqrt(2.0D * a);
        offX += -offX * a + rnd.nextGaussian() * s.offsetSdDeg * spread;
        offY += -offY * a + rnd.nextGaussian() * s.offsetSdDeg * 0.6D * spread;

        double wantYaw = seenYaw + s.prediction * rateYaw * s.delayMs + offX;
        double wantPitch = seenPitch + s.prediction * ratePitch * s.delayMs + offY + s.pitchBiasDeg;
        // The error against where the movements under way will end (the hand knows what it has sent).
        double endX = planX;
        double endY = planY;
        for (int m = 0; m < moves; m++) {
            endX += moveX[m] * (1.0D - moveDone[m]);
            endY += moveY[m] * (1.0D - moveDone[m]);
        }
        double ex = wrap(wantYaw - (baseYaw + endX));
        double ey = wantPitch - (basePitch + endY);

        if (glanceUntil < 0.0D && rnd.nextDouble() < s.glancesPerSecond * dt / 1000.0D) {
            glanceUntil = t + 150.0D + rnd.nextDouble() * 400.0D;
            glanceYaw = (rnd.nextBoolean() ? 1.0D : -1.0D) * (20.0D + rnd.nextDouble() * 70.0D);
        }
        if (glanceUntil >= 0.0D) {
            if (t > glanceUntil) {
                glanceUntil = -1.0D;
            } else {
                ex += glanceYaw;
            }
        }

        if (moves < MOVES && t >= nextMove && Math.sqrt(ex * ex + ey * ey) > s.deadZoneDeg) {
            double x = s.gain * ex * (1.0D + rnd.nextGaussian() * s.motorNoise) + rnd.nextGaussian() * s.aimNoiseDeg;
            double y = s.gain * s.pitchGain * ey * (1.0D + rnd.nextGaussian() * s.motorNoise)
                    + rnd.nextGaussian() * s.aimNoiseDeg * 0.6D;
            double amplitude = Math.sqrt(x * x + y * y);
            moveX[moves] = x;
            moveY[moves] = y;
            moveDuration[moves] = s.moveMs * (0.6D + 0.5D * log2(1.0D + amplitude / 2.0D))
                    * (0.8D + 0.4D * rnd.nextDouble());
            moveStart[moves] = t;
            moveDone[moves] = 0.0D;
            moves++;
            nextMove = t + s.refractoryMs * (0.6D + 0.8D * rnd.nextDouble());
        }
        for (int m = 0; m < moves; m++) {
            double u = Math.min(1.0D, (t + dt - moveStart[m]) / moveDuration[m]);
            double done = u * u * u * (10.0D + u * (-15.0D + 6.0D * u));
            planX += moveX[m] * (done - moveDone[m]);
            planY += moveY[m] * (done - moveDone[m]);
            moveDone[m] = done;
            if (u >= 1.0D) {
                int last = --moves;
                moveStart[m] = moveStart[last];
                moveDuration[m] = moveDuration[last];
                moveX[m] = moveX[last];
                moveY[m] = moveY[last];
                moveDone[m] = moveDone[last];
                m--;
            }
        }
        if (s.driftCounts > 0.0D) {
            planX += rnd.nextGaussian() * s.driftCounts * stepDeg;
            planY += rnd.nextGaussian() * s.driftCounts * stepDeg * 0.7D;
        }
        if (s.inertiaMs > 0.0D) {
            double k = 1.0D - Math.exp(-dt / s.inertiaMs);
            armX += (planX - armX) * k;
            armY += (planY - armY) * k;
        } else {
            armX = planX;
            armY = planY;
        }
        if (s.tremorCounts > 0.0D) {
            double keep = Math.exp(-dt / TREMOR_MS);
            double jitter = Math.sqrt(1.0D - keep * keep) * s.tremorCounts * stepDeg;
            tremorX = tremorX * keep + rnd.nextGaussian() * jitter;
            tremorY = tremorY * keep + rnd.nextGaussian() * jitter * 0.7D;
        }
        double handX = armX + tremorX;
        double handY = armY + tremorY;
        long wholeX = (long) Math.floor(handX / stepDeg);
        long wholeY = (long) Math.floor(handY / stepDeg);
        counts[0] = (int) (wholeX - sentX);
        counts[1] = (int) -(wholeY - sentY);
        sentX = wholeX;
        sentY = wholeY;
    }

    private void remember(double t, double yaw, double pitch) {
        if (histSize > 0) {
            int last = (histHead + HISTORY - 1) % HISTORY;
            yaw = histYaw[last] + wrap(yaw - histYaw[last]);
        }
        histT[histHead] = t;
        histYaw[histHead] = yaw;
        histPitch[histHead] = pitch;
        histHead = (histHead + 1) % HISTORY;
        histSize = Math.min(HISTORY, histSize + 1);
    }

    private double historyYaw(double at) {
        return history(at, histYaw);
    }

    private double historyPitch(double at) {
        return history(at, histPitch);
    }

    /** The remembered value at {@code at}, linear between frames, the oldest one before them. */
    private double history(double at, double[] values) {
        int newest = (histHead + HISTORY - 1) % HISTORY;
        int i = newest;
        for (int k = 0; k < histSize; k++) {
            if (histT[i] <= at) {
                if (k == 0) {
                    return values[i];
                }
                int later = (i + 1) % HISTORY;
                double span = histT[later] - histT[i];
                double f = span > 0.0D ? (at - histT[i]) / span : 0.0D;
                return values[i] + (values[later] - values[i]) * f;
            }
            i = (i + HISTORY - 1) % HISTORY;
        }
        return values[(histHead + HISTORY - histSize) % HISTORY];
    }

    private static double wrap(double deg) {
        double d = deg % 360.0D;
        if (d >= 180.0D) {
            d -= 360.0D;
        } else if (d < -180.0D) {
            d += 360.0D;
        }
        return d;
    }

    private static double log2(double v) {
        return Math.log(v) / Math.log(2.0D);
    }
}
