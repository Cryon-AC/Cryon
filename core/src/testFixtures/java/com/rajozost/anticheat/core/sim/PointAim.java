package com.rajozost.anticheat.core.sim;

import java.util.Random;

/**
 * An aura's aim at one point of the other player's body, {@link #height} blocks above the feet. A tick closes a share of
 * the angle left, drawn anew from {@link #shareMin} to {@link #shareMax}, turns at most {@link #most} degrees and misses
 * by {@link #wobble} degrees (one standard deviation).
 */
public final class PointAim {

    public final double height;
    public double shareMin = 1D;
    public double shareMax = 1D;
    public double most = 360D;
    public double wobble;
    /** Another point for every tick, up to this many blocks beside the middle. */
    public double side;
    /** It turns after the player's own move, right before that is sent, not at the start of the tick. */
    public boolean afterMove;
    /** The hand aims, and the aura turns for the tick of a hit alone (silent): it hits whoever is in reach. */
    public boolean forHits;

    public PointAim(double height) {
        this.height = height;
    }

    /** The yaw and pitch after a tick, turned in whole mouse steps, {@code to} the feet as the eyes see them. */
    float[] turn(Random r, double step, double[] to, float yaw, float pitch) {
        double far = Math.hypot(to[0], to[2]);
        double beside = Math.atan2(side * (2D * r.nextDouble() - 1D), far);
        double yawLeft = Math.IEEEremainder(Math.toDegrees(Math.atan2(-to[0], to[2]) + beside) - yaw, 360D);
        double pitchLeft = Math.toDegrees(Math.atan2(-to[1] - height, far)) - pitch;
        double share = shareMin + r.nextDouble() * (shareMax - shareMin);
        double turn = Math.hypot(yawLeft, pitchLeft) * share;
        share *= turn > most ? most / turn : 1D;
        return new float[] {yaw + (float) whole(yawLeft * share + wobble * r.nextGaussian(), step), (float) Math.max(-90D,
                Math.min(90D, pitch + whole(pitchLeft * share + wobble * r.nextGaussian(), step)))};
    }

    private static double whole(double turn, double step) {
        return Math.round(turn / step) * step;
    }
}
