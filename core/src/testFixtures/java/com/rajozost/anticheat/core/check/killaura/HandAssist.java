package com.rajozost.anticheat.core.check.killaura;

/**
 * An aim assist on top of the player's own hand (Vape's, Slinky's and Raven's AimAssist): in fights it adds its own
 * whole mouse counts to every frame's. Not thread-safe.
 */
final class HandAssist {

    private static final int FRAMES = 256;

    private final KillAuraSimulation.Profile p;
    /** The turn not yet a whole count. */
    private double leftX;
    private double leftY;
    /** Where the last frames drew the target, for {@link KillAuraSimulation.Profile#assistDelayMs}. */
    private final double[] at = new double[FRAMES];
    private final double[] seenYaw = new double[FRAMES];
    private final double[] seenPitch = new double[FRAMES];
    private int frames;

    HandAssist(KillAuraSimulation.Profile profile) {
        p = profile;
    }

    /**
     * Adds this frame's counts to {@code counts}. {@code targetYaw}, {@code targetPitch}: where the frame draws the
     * middle of the target, {@code distance} blocks away; {@code step}: degrees per count.
     */
    void frame(double t, double dtMs, double targetYaw, double targetPitch, double distance, float yaw, float pitch,
               double step, int[] counts) {
        int now = frames++ % FRAMES;
        at[now] = t;
        seenYaw[now] = targetYaw;
        seenPitch[now] = targetPitch;
        for (int n = 1; n < Math.min(frames, FRAMES) && t - at[now] < p.assistDelayMs; n++) {
            now = (now + FRAMES - 1) % FRAMES;
        }
        double free = p.assistFree * Math.toDegrees(Math.atan2(AimTick.HALF_WIDTH, distance));
        leftX += pull(seenYaw[now] - yaw, free, dtMs) / step;
        int whole = (int) leftX;
        leftX -= whole;
        counts[0] += whole;
        if (p.assistPitch) {
            leftY -= pull(seenPitch[now] - pitch, 0.0D, dtMs) / step;
            whole = (int) leftY;
            leftY -= whole;
            counts[1] += whole;
        }
    }

    private double pull(double error, double free, double dtMs) {
        double e = error - 360.0D * Math.round(error / 360.0D);
        e = Math.signum(e) * Math.max(0.0D, Math.abs(e) - free);
        double most = p.assistSpeed * dtMs / 50.0D;
        return Math.max(-most, Math.min(most, e * (1.0D - Math.pow(1.0D - p.assistShare, dtMs / 50.0D))));
    }
}
