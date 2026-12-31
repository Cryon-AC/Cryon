package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.Random;

/**
 * Software that follows a path and digs, as one client's own packets on flat ground: every tick it works out the yaw to
 * the middle of the next block of its path (or to what it digs) from where the last tick ended, adds a random offset
 * and turns there in whole steps of the mouse; its pitch it changes only for a block to dig. Deterministic for a seed.
 */
public final class PathBotSimulation {

    private static final int SELF = 1;
    private static final long TICK = 50_000_000L;
    private static final double SPEED = 0.21D;
    /** One step of the mouse at the default sensitivity. */
    public static final double STEP = 0.15D;

    private final ConnectionEvents sink;
    private final Random random;
    private final double offset;
    private long nanos = 1_000_000_000L;
    private double x = 0.5D;
    private double z = 0.5D;
    private float yaw;
    private float pitch = 5.0F;

    /** @param offset the farthest the random offset takes the yaw, degrees */
    public PathBotSimulation(long seed, double offset, ConnectionEvents sink) {
        this.sink = sink;
        this.random = new Random(seed);
        this.offset = offset;
        sink.serverJoinGame(nanos, SELF);
        tick(true);
    }

    /** Time of the next tick. */
    public long nanos() {
        return nanos;
    }

    private void tick(boolean moved) {
        sink.clientFlying(nanos, moved, x, 64.0D, z, true, yaw, pitch, true);
        nanos += TICK;
    }

    private void turnTo(double yawTo, double pitchTo) {
        double to = yawTo + offset * (2.0D * random.nextDouble() - 1.0D);
        yaw += (float) (Math.rint(Math.IEEEremainder(to - yaw, 360.0D) / STEP) * STEP);
        pitch += (float) (Math.rint((pitchTo - pitch) / STEP) * STEP);
    }

    /** Walks from block to block, one in six of them across. */
    public void walk(int blocks) {
        int blockX = (int) Math.floor(x);
        int blockZ = (int) Math.floor(z);
        for (int i = 0; i < blocks; i++) {
            blockZ++;
            blockX += random.nextInt(4) == 0 ? random.nextInt(3) - 1 : 0;
            while (Math.hypot(blockX + 0.5D - x, blockZ + 0.5D - z) > 0.3D) {
                turnTo(Math.toDegrees(-Math.atan2(blockX + 0.5D - x, blockZ + 0.5D - z)), pitch);
                // Not quite where it looks: the motion of the ticks before goes on.
                double way = Math.toRadians(yaw + 4.0D * random.nextGaussian());
                x -= SPEED * Math.sin(way);
                z += SPEED * Math.cos(way);
                tick(true);
            }
        }
    }

    /** Digs blocks around it for half a second each. */
    public void dig(int blocks) {
        for (int i = 0; i < blocks; i++) {
            double to = 90.0D * random.nextInt(4);
            double down = 60.0D * random.nextDouble();
            sink.clientDigging(nanos, ConnectionEvents.DIG_START);
            sink.digTarget(nanos, (int) Math.floor(x) + i, 63, (int) Math.floor(z), 1, 0, 0);
            for (int k = 0; k < 10; k++) {
                turnTo(to, down);
                tick(false);
            }
        }
    }
}
