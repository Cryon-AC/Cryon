package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.script.Aim;

import java.util.Random;

/**
 * The hand of a fighting {@link ModernClient}, as {@code script.Fighter} has it on 1.8: it follows a point on the other
 * player as it was a few ticks ago, in whole mouse counts, and clicks 9 times a second with human gaps.
 */
final class ModernHand {

    private static final int HISTORY = 16;
    /** {@code MouseHandler.turnPlayer} at a sensitivity of 50 %: 0.5 * 0.6 + 0.2, cubed, times 8 and 0.15 degrees. */
    private static final float DEGREES_PER_COUNT = 0.15F;
    private static final double MEAN_GAP_MS = 1000.0D / 9.0D;

    private final Random random;
    private final Aim aim;
    private final double[] x = new double[HISTORY];
    private final double[] y = new double[HISTORY];
    private final double[] z = new double[HISTORY];
    private int seen;
    private int reaction = 4;
    private double height = 0.7D;
    private double side;
    private double clockMs;
    private double nextClickMs;

    float yaw;
    float pitch;

    ModernHand(Random random) {
        this.random = random;
        aim = new Aim(random);
        aim.maxTurn = 25.0F;
        // As LiveHumansTest's fighters. With half of it, a hand on a player that runs in step with it turns by the same few
        // counts 6 times in 20 (AimD) more than once in 2 % of 30 second fights, with this in 0.5 %.
        aim.tremor = 0.7D;
        nextClickMs = gap();
    }

    /** The next fight: nothing seen yet. */
    void reset() {
        seen = 0;
        nextClickMs = clockMs + gap();
    }

    /**
     * The mouse of one tick: from {@code (eyeX, eyeY, eyeZ)} towards the player at {@code (px, py, pz)}, {@code tall}
     * blocks tall; {@code past}: that many blocks past its side.
     */
    void follow(double eyeX, double eyeY, double eyeZ, double px, double py, double pz, double tall, double past) {
        x[seen % HISTORY] = px;
        y[seen % HISTORY] = py;
        z[seen % HISTORY] = pz;
        seen++;
        if (random.nextInt(30) == 0) {
            reaction = 3 + random.nextInt(4);
        }
        if (random.nextInt(12) == 0) {
            height = 0.5D + random.nextDouble() * 0.4D;
            side = (random.nextDouble() - 0.5D) * 0.35D;
        }
        int i = (seen - 1 - Math.min(reaction, seen - 1)) % HISTORY;
        double dx = x[i] - eyeX;
        double dz = z[i] - eyeZ;
        double length = Math.max(0.1D, Math.hypot(dx, dz));
        double beside = past == 0.0D ? side : past + side * 0.2D;
        double ax = dx - dz / length * beside;
        double az = dz + dx / length * beside;
        float toYaw = (float) (Math.toDegrees(Math.atan2(az, ax)) - 90.0D);
        float toPitch = (float) -Math.toDegrees(Math.atan2(y[i] + height * tall - eyeY, length));
        aim.toward(Bot.wrap(toYaw - yaw), toPitch - pitch);
        yaw += Math.round(aim.turnYaw / DEGREES_PER_COUNT) * DEGREES_PER_COUNT;
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch + Math.round(aim.turnPitch / DEGREES_PER_COUNT) * DEGREES_PER_COUNT));
    }

    /**
     * How far a hand that follows nobody turns in one tick, in degrees. Not one of a few values: the second after a fight
     * is still judged, and with 8 of them one in five had 6 equal turns in 20 (AimD).
     */
    float wander() {
        return (3 + random.nextInt(40)) * DEGREES_PER_COUNT;
    }

    /** The clicks of one tick of 50 ms. */
    int clicks() {
        clockMs += 50.0D;
        int n = 0;
        while (nextClickMs <= clockMs) {
            nextClickMs += gap();
            n++;
        }
        return n;
    }

    private double gap() {
        double g = MEAN_GAP_MS * Math.exp(random.nextGaussian() * 0.28D);
        if (random.nextInt(25) == 0) {
            g += 200 + random.nextInt(400);
        }
        return Math.max(45.0D, g);
    }
}
