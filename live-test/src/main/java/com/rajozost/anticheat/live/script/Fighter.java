package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemotePlayer;

/**
 * Legit: fights one named player. Walks up to it (sprinting while far), strafes, W-taps now and then, aims like a hand
 * at a point on the body as it was a few ticks ago (reaction time), and clicks at a human rate (log-normal gaps of
 * 70-200 ms, now and then a pause). Hits land only where the 1.8.9 pick finds the target within reach; every other
 * click is a miss (swing, and the client's 10-tick miss delay).
 */
public class Fighter implements Bot.Script {

    protected final String targetName;
    protected Aim aim;
    private static final int HISTORY = 16;
    private final double[] hx = new double[HISTORY];
    private final double[] hy = new double[HISTORY];
    private final double[] hz = new double[HISTORY];
    private int hn;
    private int reaction = 4;
    private double aimHeight = 1.3D;
    private double aimSide;
    private double nextClickMs;
    private double clockMs;
    private int strafeTicks;
    private int wtap;
    /** Center distance it closes to before it stops walking forward. */
    public double keepDistance = 2.4D;
    /** Center distance below which it backs off. */
    public double minDistance = 1.4D;
    /** Clicks per second around which the gaps are drawn. */
    public double cps = 9.0D;
    /** Chance per tick of a right click (block-hit) while the crosshair is on the target. */
    public double rightClickChance;
    /**
     * Click rate drift: when above 0, {@link #cps} wanders by up to this much every second, within
     * [{@link #cpsMin}, {@link #cpsMax}] (a person speeds up in a trade and tires; 0 = a fixed rate).
     */
    public double cpsDrift;
    public double cpsMin = 5.0D;
    public double cpsMax = 14.0D;
    /** {@link Aim#motorNoise} of its hand. */
    public double motorNoise;
    /** {@link Aim#tremor} of its hand; NaN keeps the default. */
    public double tremor = Double.NaN;
    /** Chance per tick of a jump while it closes in on the ground (jump approach, crit attempts); 0 = none. */
    public double jumpChance;

    public Fighter(String targetName) {
        this.targetName = targetName;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        aim.maxTurn = 9.0F;
        aim.motorNoise = motorNoise;
        if (!Double.isNaN(tremor)) {
            aim.tremor = tremor;
        }
        nextClickMs = gap(b);
    }

    private double gap(Bot b) {
        double g = (1000.0D / cps) * Math.exp(b.random.nextGaussian() * 0.28D);
        if (b.random.nextInt(25) == 0) {
            g += 200 + b.random.nextInt(400);
        }
        return Math.max(45.0D, g);
    }

    protected RemotePlayer target(Bot b) {
        return b.player(targetName);
    }

    @Override
    public void tick(Bot b) {
        RemotePlayer t = target(b);
        clockMs += 50.0D / b.timerSpeed;
        if (t == null) {
            b.forward = 0;
            b.strafe = 0;
            b.sprintKey = false;
            hn = 0;
            return;
        }
        if (cpsDrift > 0.0D && b.ticks % 20 == 0) {
            cps = Math.max(cpsMin, Math.min(cpsMax, cps + (b.random.nextDouble() * 2.0D - 1.0D) * cpsDrift));
        }
        hx[hn % HISTORY] = t.x;
        hy[hn % HISTORY] = t.y;
        hz[hn % HISTORY] = t.z;
        hn++;
        if (b.random.nextInt(30) == 0) {
            reaction = 3 + b.random.nextInt(4);
        }
        if (b.random.nextInt(12) == 0) {
            aimHeight = 0.9D + b.random.nextDouble() * 0.7D;
            aimSide = (b.random.nextDouble() - 0.5D) * 0.35D;
        }
        int back = Math.min(reaction, hn - 1);
        int i = (hn - 1 - back) % HISTORY;
        double ax = hx[i];
        double ay = hy[i] + aimHeight;
        double az = hz[i];
        double dx = t.x - b.p.x;
        double dz = t.z - b.p.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        // A point beside the centre, across the line of sight.
        ax += -dz / Math.max(dist, 0.1D) * aimSide;
        az += dx / Math.max(dist, 0.1D) * aimSide;
        float[] rot = b.rotationTo(ax, ay, az);
        // Never look so far down that the ground is picked instead of the player.
        aim.toward(b, rot[0], Math.min(rot[1], 16.0F));
        // Movement: close in, strafe, W-tap.
        if (wtap > 0) {
            wtap--;
            b.forward = 0;
        } else {
            b.forward = dist > keepDistance ? 1 : (dist < minDistance ? -1 : 0);
        }
        b.sprintKey = dist > 3.2D;
        if (--strafeTicks <= 0) {
            strafeTicks = 8 + b.random.nextInt(25);
            b.strafe = b.random.nextInt(3) - 1;
        }
        b.jump = b.p.collidedHorizontally;
        if (jumpChance > 0.0D && b.onGround() && b.forward > 0 && b.random.nextDouble() < jumpChance) {
            b.jump = true;
        }
        // Clicks: human gaps, only while the target is close.
        if (dist < 4.5D) {
            while (nextClickMs <= clockMs) {
                b.attackClicks++;
                nextClickMs += gap(b);
            }
            if (b.attackClicks > 0 && b.hitEntity != null && b.sprinting && b.random.nextInt(4) == 0) {
                wtap = 2 + b.random.nextInt(3);
            }
            if (b.hitBlock[0] != Integer.MIN_VALUE || (b.hitEntity != null && b.hitEntity != t)) {
                b.attackClicks = 0; // not into the ground, not at a bystander
            }
            if (b.hitEntity == t && rightClickChance > 0 && b.random.nextDouble() < rightClickChance) {
                b.usePresses++;
            }
        } else {
            nextClickMs = clockMs + gap(b);
        }
    }
}
