package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemotePlayer;

/**
 * Legit: a {@link Fighter} that plays like someone who practises. It holds sprint while it closes in and resets it after
 * a sprint hit (lets go of forward, steps back, or taps sneak, a human one to four ticks later), keeps a combo at the
 * end of its reach, jumps into some knockbacks (late, early or not at all), and blocks with its sword between hits.
 * Every habit has a chance, so no tick pattern repeats.
 */
public final class Duelist extends Fighter {

    /** Chance that a sprint hit is followed by a sprint reset. */
    public double resetChance = 0.8D;
    /** Chance that a hit is followed by a block (sword held: right click, then two to six ticks). */
    public double blockChance;
    /** Chance that a knockback is answered with a jump. */
    public double jumpResetChance;
    /** Sprint resets, blocks and knockback jumps done. */
    public int resets;
    public int blocks;
    public int kbJumps;

    private int resetIn = -1;
    private int resetTicks;
    private int resetKind;
    private int blockIn = -1;
    private int blockTicks;
    private int jumpIn = -1;
    private int attacksSeen;
    private double lastMotionY;

    public Duelist(String targetName) {
        super(targetName);
        keepDistance = 2.6D;
        minDistance = 1.8D;
    }

    @Override
    public void tick(Bot b) {
        boolean hit = b.attacksSent > attacksSeen;
        attacksSeen = b.attacksSent;
        // A knockback set the motion between two ticks: the only way it points up this fast on the ground.
        boolean knocked = b.onGround() && b.p.motionY > 0.2D && lastMotionY < 0.2D;
        lastMotionY = b.p.motionY;
        super.tick(b);
        RemotePlayer t = target(b);
        b.sneakKey = false;
        if (t == null) {
            b.useKey = false;
            return;
        }
        double dx = t.x - b.p.x;
        double dz = t.z - b.p.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        b.sprintKey = b.forward > 0;
        if (hit && resetIn < 0 && resetTicks == 0 && b.random.nextDouble() < resetChance) {
            resetIn = b.random.nextInt(3);
            resetKind = b.random.nextInt(8);
        }
        if (resetIn >= 0 && resetIn-- == 0) {
            resetTicks = 1 + b.random.nextInt(3);
            resets++;
        }
        if (resetTicks > 0) {
            resetTicks--;
            if (resetKind == 0) {
                b.sneakKey = true; // shift tap
            } else {
                b.forward = resetKind <= 2 && dist < 2.8D ? -1 : 0; // s-tap or w-tap
                b.sprintKey = false;
            }
        }
        if (knocked && b.random.nextDouble() < jumpResetChance) {
            jumpIn = b.random.nextInt(3);
        }
        if (jumpIn >= 0 && jumpIn-- == 0) {
            b.jump = true;
            kbJumps++;
        }
        if (hit && blockIn < 0 && blockTicks == 0 && b.random.nextDouble() < blockChance) {
            blockIn = b.random.nextInt(2);
        }
        if (blockIn >= 0 && blockIn-- == 0) {
            blockTicks = 2 + b.random.nextInt(5);
            blocks++;
        }
        b.useKey = blockTicks > 0;
        if (blockTicks > 0) {
            blockTicks--;
        }
    }
}
