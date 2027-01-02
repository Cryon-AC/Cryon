package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.core.sim.HumanHand;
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
    /** Never looks further down, where the ground is picked instead of the player. */
    protected float maxPitch = 16.0F;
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

    /** A corpus player's hand instead of {@link Aim} (null = Aim). Its sensitivity becomes the bot's. */
    public HumanHand.Skill skill;
    private HumanHand hand;
    private double homeCps;
    private final int[] counts = new int[2];
    private float lastDirYaw;
    private float lastDirPitch;
    private boolean lastDirKnown;
    private static final int HAND_FRAMES = 5;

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
        homeCps = cps;
        nextClickMs = gap(b);
        if (skill != null) {
            hand = new HumanHand(skill, b.random);
            b.sensitivity = skill.sensitivity;
        }
    }

    /**
     * The hand follows the target's direction over this tick in {@value #HAND_FRAMES} frames (between ticks the client
     * draws the target on its way) and turns in whole counts. Reaction and aim point are the hand's own.
     */
    private void handTowards(Bot b, float yaw, float pitch) {
        if (!lastDirKnown) {
            lastDirYaw = yaw;
            lastDirPitch = pitch;
            lastDirKnown = true;
        }
        double step = b.mouseStep();
        float fromYaw = b.handYaw();
        float fromPitch = b.handPitch();
        double turn = Bot.wrap(yaw - lastDirYaw);
        double dt = 50.0D / HAND_FRAMES;
        int right = 0;
        int up = 0;
        for (int k = 1; k <= HAND_FRAMES; k++) {
            double part = (double) k / HAND_FRAMES;
            float vy = (float) (fromYaw + right * step);
            double ty = vy + Bot.wrap((float) (lastDirYaw + turn * part - vy));
            hand.frame(b.ticks * 50.0D + (k - 1) * dt, dt, ty, lastDirPitch + (pitch - lastDirPitch) * part, vy,
                    (float) (fromPitch - up * step), step, counts);
            right += counts[0];
            up += counts[1];
        }
        lastDirYaw = yaw;
        lastDirPitch = pitch;
        b.turnYaw = (float) (right * step);
        b.turnPitch = (float) (-up * step);
    }

    private double gap(Bot b) {
        double g = (1000.0D / cps) * Math.exp(b.random.nextGaussian() * 0.28D);
        if (b.random.nextInt(25) == 0) {
            g += 200 + b.random.nextInt(400);
        }
        return Math.max(45.0D, g);
    }

    /** The player it fights. */
    public String targetName() {
        return targetName;
    }

    /** How high on {@code t} it aims, from the height it would aim at on a player. */
    protected double aimHeight(RemotePlayer t, double onPlayer) {
        return onPlayer;
    }

    protected RemotePlayer target(Bot b) {
        return b.player(targetName);
    }

    /** Whether it holds back its click because {@code r} stands in front of its target. */
    protected boolean bystander(RemotePlayer r) {
        return true;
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
            nextClickMs = Math.max(nextClickMs, clockMs); // no clicks saved up for the player that comes back
            if (hand != null) {
                hand.reset();
                lastDirKnown = false;
            }
            return;
        }
        if (cpsDrift > 0.0D && b.ticks % 20 == 0) {
            // Around its own rate: a walk without a home went from 5 to 12 within a minute, a change of player (ShiftA).
            cps = Math.max(cpsMin, Math.min(cpsMax, cps + (b.random.nextDouble() * 2.0D - 1.0D) * cpsDrift
                    + (homeCps - cps) * 0.2D));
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
        double ay = hy[i] + aimHeight(t, aimHeight);
        double az = hz[i];
        double dx = t.x - b.p.x;
        double dz = t.z - b.p.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        // A point beside the centre, across the line of sight.
        ax += -dz / Math.max(dist, 0.1D) * aimSide;
        az += dx / Math.max(dist, 0.1D) * aimSide;
        float[] rot = b.rotationTo(ax, ay, az);
        if (hand != null) {
            float[] now = b.rotationTo(t.x, t.y + aimHeight(t, 1.2D), t.z);
            handTowards(b, now[0], Math.min(now[1], maxPitch - 2.0F));
        } else {
            aim.toward(b, rot[0], Math.min(rot[1], maxPitch));
        }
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
            boolean other = b.hitEntity != null && b.hitEntity != t;
            if (b.hitBlock[0] != Integer.MIN_VALUE || other && bystander(b.hitEntity)) {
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
