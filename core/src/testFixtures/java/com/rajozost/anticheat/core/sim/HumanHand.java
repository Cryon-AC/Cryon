package com.rajozost.anticheat.core.sim;

import java.util.Random;

/**
 * A human hand on the mouse in a fight, fitted to the legit corpus ({@code docs/HUMAN-MODEL.md}): what a player does
 * with the target's direction, frame by frame, as whole mouse counts.
 * <ul>
 *   <li>Perception: the hand sees the target's direction {@link Skill#delayMs} late and extrapolates its turn rate over
 *       that delay by {@link Skill#prediction}.</li>
 *   <li>Aim point: the player aims at a point that wanders over the body (Ornstein-Uhlenbeck, {@link Skill#offsetSdDeg},
 *       {@link Skill#offsetTauMs}), {@link Skill#pitchBiasDeg} above or below its middle.</li>
 *   <li>Submovements (intermittent control): when the error is above {@link Skill#deadZoneDeg} and the last movement is
 *       at least {@link Skill#refractoryMs} (0.6-1.4 x) old, the hand starts a minimum-jerk movement of
 *       {@link Skill#gain} times the error (pitch: times {@link Skill#pitchGain}), with signal-dependent motor noise
 *       ({@link Skill#motorNoise} of the movement) and a constant part ({@link Skill#aimNoiseDeg}); it lasts
 *       {@link Skill#moveMs} x (0.6 + 0.5 log2(1 + amplitude / 2 deg)) x 0.8-1.2 (Fitts). Between movements the hand
 *       rests: a turn under one mouse count sends no rotation.</li>
 *   <li>Tremor: {@link Skill#tremorCounts} counts per frame (standard deviation), mostly lost to the whole counts.</li>
 *   <li>Glances: {@link Skill#glancesPerSecond} times a second the player looks 20-90 deg away for 150-550 ms.</li>
 * </ul>
 * The hand keeps its own continuous position and sends the whole counts it crossed, so the rotation is
 * {@code counts x step} exactly as {@code EntityRenderer} turns it (the generator applies the counts). Not thread-safe.
 */
public final class HumanHand {

    /** One player's hand. Values fitted per legit corpus trace by matching the per-tick rotation statistics. */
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

        public Skill(String trace, float sensitivity, double delayMs, double prediction, double gain,
                     double deadZoneDeg, double refractoryMs, double motorNoise, double aimNoiseDeg,
                     double offsetSdDeg, double offsetTauMs, double pitchGain, double glancesPerSecond,
                     double tremorCounts, double moveMs, double pitchBiasDeg) {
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
        }

        /** Degrees one mouse count turns at this sensitivity ({@code EntityRenderer}: 0.15 x 8 f^3, f = 0.6 s + 0.2). */
        public double stepDeg() {
            float f = sensitivity * 0.6F + 0.2F;
            return 0.15D * f * f * f * 8.0D;
        }

        @Override
        public String toString() {
            return trace;
        }
    }

    /** The hands of the legit corpus players, one per trace (fitted 2026-12-22, {@code docs/HUMAN-MODEL.md}). */
    public static final Skill[] CORPUS = {
            new Skill("legit-pvp-a-01", 0.406F, 60, 0.383, 0.958, 0.846, 93.6, 0.363, 0.0, 2.64, 2838, 0.504, 0.18,
                    0.41, 40, -1.0),
            new Skill("legit-pvp-b-01", 0.211F, 112, 0.469, 1.051, 5.88, 45.6, 0.275, 0.0, 3.11, 2198, 0.54, 0.169,
                    0.141, 53.6, -0.67),
            new Skill("legit-player-02", 0.211F, 68, 0.343, 0.886, 6.0, 91.2, 0.34, 0.808, 3.43, 1560, 0.416, 0.0,
                    0.261, 40, -7.08),
            new Skill("legit-player-lag-340ms", 0.211F, 60, 0.501, 0.849, 2.81, 114, 0.151, 0.508, 1.21, 1252, 0.429,
                    0.234, 0.23, 40, 4.59),
            new Skill("legit-player-lag150-330ms", 0.211F, 62, 0.639, 0.661, 5.58, 88.9, 0.085, 0.151, 2.44, 1938,
                    0.423, 0.143, 0.287, 41.4, -0.39),
            new Skill("legit-player-lag75-190ms", 0.211F, 60, 0.392, 0.917, 2.63, 95.8, 0.02, 0.434, 1.77, 3000,
                    0.482, 0.076, 0.172, 40, 2.35),
            new Skill("legit-player-lag75-drop3", 0.211F, 91, 0.618, 0.893, 3.83, 97.7, 0.062, 0.504, 1.41, 1992,
                    0.381, 0.0, 0.154, 55.1, 0.93),
            new Skill("legit-drop4-alfa", 0.211F, 61, 0.617, 0.923, 4.82, 135, 0.078, 0.33, 4.53, 1259, 0.653, 0.06,
                    0.162, 59.4, -5.98),
            new Skill("legit-drop4-delta002", 0.141F, 64, 1.0, 0.892, 0.861, 137, 0.083, 0.432, 3.92, 1984, 0.317,
                    0.071, 0.311, 57.6, -4.11),
            new Skill("legit-lag75-alfa-02", 0.211F, 65, 0.631, 0.801, 0.893, 116, 0.164, 0.737, 3.33, 2374, 0.284,
                    0.317, 0.215, 40, 4.05),
            new Skill("legit-lag75-delta002-02", 0.141F, 149, 0.748, 0.709, 1.89, 87.0, 0.144, 0.717, 2.99, 2622,
                    0.282, 0.0, 0.188, 40, 1.43),
            new Skill("keepsprint-slinky-trace6", 0.211F, 115, 0.844, 0.903, 3.39, 252, 0.163, 0.495, 3.28, 2822,
                    0.646, 0.2, 0.095, 74.9, 5.44),
            new Skill("velocity-LEGITCPS034", 0.437F, 105, 0.678, 1.15, 5.65, 141, 0.046, 0.717, 4.0, 2294, 0.464,
                    0.0, 0.016, 107, 8.0),
            new Skill("legit-highping-200ms-25min", 0.211F, 91, 0.008, 0.565, 3.71, 189, 0.241, 0.808, 0.856, 2125,
                    0.257, 0.0, 0.012, 75.2, -6.7),
    };

    /** Frames of target directions kept for the perception delay (at most ~0.5 s at 240 fps). */
    private static final int HISTORY = 128;

    private final Skill s;
    private final Random rnd;
    private final double[] histT = new double[HISTORY];
    private final double[] histYaw = new double[HISTORY];
    private final double[] histPitch = new double[HISTORY];
    private int histHead;
    private int histSize;

    /** Continuous hand position (degrees) and the whole counts already sent, relative to the reset. */
    private double handX;
    private double handY;
    private long sentX;
    private long sentY;
    private double baseYaw;
    private double basePitch;
    private boolean started;

    private double offX;
    private double offY;
    private boolean moving;
    private double moveStart;
    private double moveDuration;
    private double moveX;
    private double moveY;
    private double moveDone;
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
        moving = false;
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
            handX = 0.0D;
            handY = 0.0D;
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
        double ex = wrap(wantYaw - (baseYaw + handX));
        double ey = wantPitch - (basePitch + handY);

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

        if (!moving && t >= nextMove && Math.sqrt(ex * ex + ey * ey) > s.deadZoneDeg) {
            moveX = s.gain * ex * (1.0D + rnd.nextGaussian() * s.motorNoise) + rnd.nextGaussian() * s.aimNoiseDeg;
            moveY = s.gain * s.pitchGain * ey * (1.0D + rnd.nextGaussian() * s.motorNoise)
                    + rnd.nextGaussian() * s.aimNoiseDeg * 0.6D;
            double amplitude = Math.sqrt(moveX * moveX + moveY * moveY);
            moveDuration = s.moveMs * (0.6D + 0.5D * log2(1.0D + amplitude / 2.0D)) * (0.8D + 0.4D * rnd.nextDouble());
            moveStart = t;
            moveDone = 0.0D;
            moving = true;
            nextMove = t + s.refractoryMs * (0.6D + 0.8D * rnd.nextDouble());
        }
        if (moving) {
            double u = Math.min(1.0D, (t + dt - moveStart) / moveDuration);
            double done = u * u * u * (10.0D + u * (-15.0D + 6.0D * u));
            handX += moveX * (done - moveDone);
            handY += moveY * (done - moveDone);
            moveDone = done;
            if (u >= 1.0D) {
                moving = false;
            }
        }
        if (s.tremorCounts > 0.0D) {
            handX += rnd.nextGaussian() * s.tremorCounts * stepDeg;
            handY += rnd.nextGaussian() * s.tremorCounts * stepDeg * 0.7D;
        }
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
