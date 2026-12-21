package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * A straight course: walks or sprints along +x (yaw -90) on the line {@code z}, jumping every {@code jumpEvery} ticks
 * on the ground (0: never), optionally blocking with a sword. Legit as it is; the cheat fields make the cheat twin of
 * the same course, so the two can be compared by how far each got ({@code LiveLagTest}: a cheat with setbacks must end
 * no farther than its legit twin).
 */
public class Runner implements Bot.Script {

    protected final double z;
    protected Aim aim;
    /** Sprint key held. */
    public boolean sprint = true;
    /** Ticks between jumps on the ground, 0 = no jumps. */
    public int jumpEvery;
    /** Holds use with a sword in hand (blocking: the 0.2 slowdown applies, unless {@link #noSlow}). */
    public boolean block;
    /** Speed: each tick's horizontal move is this many times as long (1 = legit). */
    public double speed = 1.0D;
    /** NoSlow: the bot's own flag (full speed while blocking). */
    public boolean noSlow;
    /** Timer: the bot's tick rate (1 = legit). */
    public double timer = 1.0D;
    /** Glide: no fall after a jump (hovers until the next jump, as {@link Cheats#fly}). */
    public boolean glide;
    private double x0;
    private double y0;
    private double z0;
    private int t;

    public Runner(double z) {
        this.z = z;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
    }

    @Override
    public void tick(Bot b) {
        if (t++ == 0) {
            // From the first scripted tick, not from the join: before the run the bot only stands at its start.
            b.noSlow = noSlow;
            b.timerSpeed = timer;
        }
        x0 = b.p.x;
        y0 = b.p.y;
        z0 = b.p.z;
        if (block) {
            int slot = b.hotbarSlotOf(267);
            if (slot >= 0 && slot != b.heldSlot) {
                b.selectSlot(slot);
            }
        }
        aim.toward(b, -90.0F + (float) ((z - b.p.z) * 10.0D), 5.0F);
        b.forward = 1;
        b.strafe = 0;
        b.sneakKey = false;
        b.sprintKey = sprint;
        b.useKey = block;
        b.jump = jumpEvery > 0 && t % jumpEvery == 0;
    }

    @Override
    public void afterMove(Bot b) {
        if (speed != 1.0D) {
            b.p.x = x0 + (b.p.x - x0) * speed;
            b.p.z = z0 + (b.p.z - z0) * speed;
        }
        if (glide && !b.p.onGround && b.p.motionY < 0.0D && b.p.y < y0) {
            b.p.y = y0;
            b.p.motionY = 0.0D;
        }
    }
}
