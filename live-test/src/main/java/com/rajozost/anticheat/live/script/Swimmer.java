package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * Legit: swims in a pool dug into the ground ({@link #pool}) and walks on its bank. Goals alternate between points in
 * the water and on the bank. In the water it holds jump most of the time (stays at the surface), lets go now and then
 * to sink for a moment, and holds it against the bank to climb out (1.8.9: a jump in water against a wall with room
 * above lifts 0.3). It sprints on land now and then, never sneaks in the water.
 */
public final class Swimmer implements Bot.Script {

    private final int x0;
    private final int z0;
    private final int x1;
    private final int z1;
    private Aim aim;
    private double goalX;
    private double goalZ;
    private int goalTicks;
    private int sinkTicks;
    private int pauseTicks;
    /** Ticks spent in water, and times it climbed out onto the bank. */
    public int waterTicks;
    public int exits;
    private boolean wasInWater;

    /** The pool's corners (inclusive); water from y 1 to the ground's top block. */
    public Swimmer(int x0, int z0, int x1, int z1) {
        this.x0 = x0;
        this.z0 = z0;
        this.x1 = x1;
        this.z1 = z1;
    }

    /** The command that fills the pool with water sources (the ground's dirt and grass replaced). */
    public static String pool(int x0, int z0, int x1, int z1, int topY) {
        return String.format("fill %d 1 %d %d %d %d water", x0, z0, x1, topY, z1);
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        aim.maxTurn = 12.0F;
        newGoal(b, true);
    }

    private void newGoal(Bot b, boolean water) {
        if (water) {
            goalX = x0 + 0.8D + b.random.nextDouble() * (x1 - x0 - 0.6D);
            goalZ = z0 + 0.8D + b.random.nextDouble() * (z1 - z0 - 0.6D);
        } else {
            // A point on the bank, 2-4 blocks out from a random side.
            int side = b.random.nextInt(4);
            double out = 2.0D + b.random.nextDouble() * 2.0D;
            double along = b.random.nextDouble();
            switch (side) {
                case 0:
                    goalX = x0 - out;
                    goalZ = z0 + along * (z1 - z0 + 1);
                    break;
                case 1:
                    goalX = x1 + 1 + out;
                    goalZ = z0 + along * (z1 - z0 + 1);
                    break;
                case 2:
                    goalX = x0 + along * (x1 - x0 + 1);
                    goalZ = z0 - out;
                    break;
                default:
                    goalX = x0 + along * (x1 - x0 + 1);
                    goalZ = z1 + 1 + out;
                    break;
            }
        }
        goalTicks = 100 + b.random.nextInt(160);
    }

    @Override
    public void tick(Bot b) {
        boolean water = b.p.inWater;
        if (water) {
            waterTicks++;
        } else if (wasInWater && b.onGround()) {
            exits++;
        }
        if (!water && b.onGround()) {
            wasInWater = false;
        } else if (water) {
            wasInWater = true;
        }
        b.sneakKey = false;
        b.strafe = 0;
        if (pauseTicks > 0) {
            pauseTicks--;
            b.forward = 0;
            b.sprintKey = false;
            b.jump = water;
            aim.toward(b, b.yaw + (float) (b.random.nextGaussian() * 4.0D), 10.0F);
            return;
        }
        double dx = goalX - b.p.x;
        double dz = goalZ - b.p.z;
        if (--goalTicks <= 0 || dx * dx + dz * dz < 1.0D) {
            boolean inPool = goalX >= x0 && goalX <= x1 + 1 && goalZ >= z0 && goalZ <= z1 + 1;
            newGoal(b, !inPool || b.random.nextInt(3) == 0);
            if (b.random.nextInt(3) == 0) {
                pauseTicks = 10 + b.random.nextInt(25);
            }
            return;
        }
        float want = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
        float pitch = water ? 5.0F : 12.0F;
        aim.toward(b, want + (float) (b.random.nextGaussian() * 3.0D), pitch + (float) (b.random.nextGaussian()
                * 3.0D));
        b.forward = 1;
        if (water) {
            b.sprintKey = false;
            if (sinkTicks > 0) {
                sinkTicks--;
                b.jump = false;
            } else {
                b.jump = true;
                if (b.random.nextInt(70) == 0) {
                    sinkTicks = 4 + b.random.nextInt(10);
                }
            }
            if (b.p.collidedHorizontally) {
                b.jump = true;
                sinkTicks = 0;
            }
        } else {
            b.sprintKey = b.random.nextInt(4) != 0 || b.sprinting;
            b.jump = b.p.collidedHorizontally && b.onGround();
        }
    }
}
