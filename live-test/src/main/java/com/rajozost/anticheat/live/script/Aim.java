package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

import java.util.Random;

/**
 * A hand on a mouse: each tick it turns a varying share of the way to where it wants to look (no fixed share, so no
 * smoothing pattern), with tremor, at most a hand's speed per tick. The bot turns it into whole mouse counts.
 */
public final class Aim {

    private final Random r;
    /** Largest turn per tick, degrees. */
    public float maxTurn = 12.0F;
    /** Share of the error turned per tick: drawn from [min, max] every tick. */
    public double minShare = 0.2D;
    public double maxShare = 0.75D;
    /** Tremor, degrees per tick (standard deviation). */
    public double tremor = 0.35D;

    /**
     * Motor noise that grows with the turn (a hand's error is about proportional to its speed): standard deviation as a
     * share of the turn, on top of {@link #tremor}. 0 = tremor only.
     */
    public double motorNoise;

    /** Degrees still off the target at the last {@link #toward} (the larger of yaw and pitch). */
    public float error;
    /** The turn of the last {@link #toward}, degrees. */
    public float turnYaw;
    public float turnPitch;

    public Aim(Random r) {
        this.r = r;
    }

    /** Sets the bot's turn for this tick towards {@code yaw, pitch}. */
    public void toward(Bot b, float yaw, float pitch) {
        toward(Bot.wrap(yaw - b.yaw), pitch - b.pitch);
        b.turnYaw = turnYaw;
        b.turnPitch = turnPitch;
    }

    /** Draws this tick's turn for a hand that is {@code ey, ep} degrees off. */
    public void toward(float ey, float ep) {
        error = Math.max(Math.abs(ey), Math.abs(ep));
        double share = minShare + r.nextDouble() * (maxShare - minShare);
        double ty = ey * share + r.nextGaussian() * tremor;
        double tp = ep * share + r.nextGaussian() * tremor * 0.6D;
        if (motorNoise > 0.0D) {
            ty += r.nextGaussian() * motorNoise * Math.abs(ty);
            tp += r.nextGaussian() * motorNoise * Math.abs(tp);
        }
        boolean yawRest = Math.abs(ey) < 0.4F && r.nextInt(3) > 0;
        if (yawRest) {
            ty = 0.0D; // a hand at rest on the target does not twitch every tick
        }
        // The vertical axis rests only with the hand: a hand that moves the mouse sideways wobbles up and down too
        // (real legit traces track at most 6 ticks with a frozen pitch, AimO). Same draws as before.
        if (Math.abs(ep) < 0.4F && r.nextInt(3) > 0 && yawRest) {
            tp = 0.0D;
        }
        turnYaw = (float) limit(ty, maxTurn);
        turnPitch = (float) limit(tp, maxTurn * 0.6D);
    }

    /** A hand's speed is not a fixed cap: a turn beyond it is cut to a random 55-100 % of it. */
    private double limit(double v, double m) {
        if (Math.abs(v) <= m) {
            return v;
        }
        return Math.signum(v) * m * (0.55D + r.nextDouble() * 0.45D);
    }

    /** Turns towards a point in the world. */
    public void toward(Bot b, double x, double y, double z) {
        float[] rot = b.rotationTo(x, y, z);
        toward(b, rot[0], rot[1]);
    }
}
