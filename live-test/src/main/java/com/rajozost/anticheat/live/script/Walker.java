package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * Legit: walks between random points around a home position, sprints most of the way, jumps now and then and when it
 * walks into something, sneaks for a while, stops, and opens its inventory for a second or two (keys up meanwhile).
 */
public class Walker implements Bot.Script {

    protected final double homeX;
    protected final double homeZ;
    protected final double radius;
    protected Aim aim;
    private double goalX;
    private double goalZ;
    private float lookPitch;
    private int goalTicks;
    private int sneakTicks;
    private int pauseTicks;
    private int screenTicks;
    private int nextScreen;
    /** Opens the inventory now and then. */
    public boolean inventory = true;

    public Walker(double homeX, double homeZ, double radius) {
        this.homeX = homeX;
        this.homeZ = homeZ;
        this.radius = radius;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        nextScreen = 200 + b.random.nextInt(200);
        newGoal(b);
    }

    private void newGoal(Bot b) {
        double a = b.random.nextDouble() * Math.PI * 2.0D;
        double d = radius * Math.sqrt(b.random.nextDouble());
        goalX = homeX + Math.cos(a) * d;
        goalZ = homeZ + Math.sin(a) * d;
        goalTicks = 60 + b.random.nextInt(140);
        lookPitch = (float) (b.random.nextGaussian() * 8.0D + 8.0D);
    }

    @Override
    public void tick(Bot b) {
        if (screenTicks > 0) {
            if (--screenTicks == 0) {
                b.closeScreen();
                nextScreen = 200 + b.random.nextInt(300);
            }
            b.forward = 0;
            b.strafe = 0;
            b.jump = false;
            return;
        }
        if (inventory && --nextScreen <= 0 && b.onGround()) {
            b.openInventory();
            screenTicks = 20 + b.random.nextInt(25);
            return;
        }
        if (pauseTicks > 0) {
            pauseTicks--;
            b.forward = 0;
            b.strafe = 0;
            b.jump = false;
            b.sprintKey = false;
            aim.toward(b, b.yaw + (float) (b.random.nextGaussian() * 6.0D), lookPitch);
            return;
        }
        double dx = goalX - b.p.x;
        double dz = goalZ - b.p.z;
        if (--goalTicks <= 0 || dx * dx + dz * dz < 1.5D) {
            newGoal(b);
            if (b.random.nextInt(4) == 0) {
                pauseTicks = 10 + b.random.nextInt(30);
            }
        }
        float want = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
        aim.toward(b, want + (float) (b.random.nextGaussian() * 3.0D), lookPitch);
        b.forward = 1;
        b.strafe = b.random.nextInt(25) == 0 ? b.random.nextInt(3) - 1 : b.strafe;
        if (b.random.nextInt(60) == 0) {
            b.strafe = 0;
        }
        if (sneakTicks > 0) {
            sneakTicks--;
            b.sneakKey = sneakTicks > 0;
        } else if (b.random.nextInt(300) == 0) {
            sneakTicks = 20 + b.random.nextInt(40);
            b.sneakKey = true;
        }
        b.sprintKey = !b.sneakKey && b.random.nextInt(10) != 0;
        b.jump = b.p.collidedHorizontally || b.random.nextInt(40) == 0;
    }
}
