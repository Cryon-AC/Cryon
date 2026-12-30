package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.Random;

/**
 * A player who throws potions at the ground again and again, by hand or with a module that turns for the throw only
 * on the server's side. The mouse moves in continuous time and is read once a frame in whole counts; the look adds them up
 * in floats as {@code Entity.setAngles} does, so a hand that comes back lands on a look of its own mouse.
 */
public final class ThrowSimulation {

    /** Settings of one run. */
    public static final class Config {
        public long seed = 1;
        public int throwsDone = 100;
        public double fps = 144;
        /** The options' sensitivity, 0 to 1 (100 % is 0.5). */
        public double sensitivity = 0.3;
        /** Length of the turn down and of the one back, in ms (each differs by {@link #spread}). */
        public double downMs = 130;
        public double upMs = 150;
        public double spread = 0.2;
        /** The pitch the hand turns to; beyond 90 it slams into the end. */
        public double downTo = 80;
        public double holdMs = 100;
        /** Error at the end of a turn as a share of it, across it, and how exactly corrections end (degrees). */
        public double error = 0.06;
        public double sideways = 0.05;
        public double precision = 1.0;
        /** Speed of what the player looks at, degrees a second; 0 stands still. */
        public double wander = 20;
        /** Share of throws with a frame that hangs 100-300 ms around them. */
        public double hangs = 0;
        /** Ticks a module holds its look for the throw; 0: by hand. */
        public int moduleTicks = 0;
        /** Degrees a tick the module turns at most, there and back. */
        public double moduleSpeed = 180;
        /** The module draws its pitch anew every tick. */
        public boolean moduleShakes = false;
        public int item = 373;
        public int data = 16421;
        /** The use has its rotation (1.21+ client and server): a module's is the one it looks at the ground with. */
        public boolean named;
    }

    private static final long MS = 1_000_000L;

    private final Config cfg;
    private final ConnectionEvents out;
    private final Random r;
    private final double step;
    private float yaw;
    private float pitch;
    /** Where the mouse is and what the client read of it, in counts. */
    private double mouseX;
    private double mouseY;
    private long readX;
    private long readY;
    /** What the player looks at. */
    private double aimYaw;
    private double aimPitch;
    private double goalYaw;
    private double goalPitch;
    private double aimUntil;
    /** The running turn: from, to (counts), start and length. */
    private double fromX;
    private double fromY;
    private double toX;
    private double toY;
    private double turnStart;
    private double turnMs = 1;
    private double now;
    private double nextTick = 50;
    private double hangFrom;
    private boolean use;
    /** Ticks the module still holds its look, the one of them it throws after, and the look as sent. */
    private int module;
    private int throwAt;
    private float sentYaw;
    private float sentPitch;
    private float modulePitch;
    private long tick;

    public ThrowSimulation(Config cfg, ConnectionEvents out) {
        this.cfg = cfg;
        this.out = out;
        this.r = new Random(cfg.seed);
        double f = cfg.sensitivity * 0.6 + 0.2;
        this.step = f * f * f * 8 * 0.15;
        yaw = sentYaw = r.nextFloat() * 360F - 180F;
        pitch = sentPitch = r.nextFloat() * 20F;
        aimYaw = goalYaw = yaw;
        aimPitch = goalPitch = pitch;
    }

    public void run() {
        out.serverJoinGame(0L, 1);
        // An answer after the join shows that the client stands in the world.
        out.serverTransaction(0L, 0, (short) -1, false);
        out.clientTransaction(MS, 0, (short) -1, true);
        for (int i = 0; i < cfg.throwsDone; i++) {
            follow(2_000 + r.nextInt(2_000));
            hangFrom = r.nextDouble() < cfg.hangs ? now + r.nextInt(400) : Double.MAX_VALUE;
            if (cfg.moduleTicks > 0) {
                modulePitch = 80 + r.nextFloat() * 10;
                module = cfg.moduleTicks;
                throwAt = 1 + r.nextInt(module);
                follow(1_500);
            } else {
                byHand();
            }
        }
        follow(2_000);
    }

    private void byHand() {
        double down = cfg.downTo + 4 * r.nextGaussian() - pitch;
        turn(cfg.sideways * down * r.nextGaussian(), down, length(cfg.downMs));
        double thrown = now + Math.max(20, cfg.holdMs * (1 + 0.3 * r.nextGaussian()));
        framesUntil(thrown - cfg.holdMs / 2);
        use = true;
        framesUntil(thrown);
        // Back to what the player looked at, wherever the end of the pitch left the mouse.
        double way = Math.hypot(aimYaw - yaw, aimPitch - pitch);
        turn(aimYaw - yaw + cfg.sideways * way * r.nextGaussian(),
                aimPitch - pitch + cfg.error * way * r.nextGaussian(), length(cfg.upMs));
    }

    private double length(double ms) {
        return ms * Math.max(0.5, 1 + cfg.spread * r.nextGaussian());
    }

    /** The player keeps to what it looks at, with a correction every 100-250 ms where that is off. */
    private void follow(double ms) {
        double end = now + ms;
        while (now < end) {
            framesUntil(Math.min(end, now + 100 + r.nextInt(150)));
            double x = aimYaw - yaw;
            double y = aimPitch - pitch;
            if (Math.hypot(x, y) > cfg.precision) {
                turn(x + 0.1 * x * r.nextGaussian() + cfg.precision / 3 * r.nextGaussian(),
                        y + 0.1 * y * r.nextGaussian() + cfg.precision / 3 * r.nextGaussian(),
                        80 + r.nextInt(80));
            }
        }
    }

    /** A turn of the hand: slow, fast, slow (minimum jerk). */
    private void turn(double byYaw, double byPitch, double ms) {
        fromX = mouseX;
        fromY = mouseY;
        toX = mouseX + byYaw / step;
        toY = mouseY + byPitch / step;
        turnStart = now;
        turnMs = ms;
        framesUntil(now + ms);
    }

    private void framesUntil(double end) {
        while (now < end) {
            double frame = 1000 / cfg.fps * (1 + 0.05 * r.nextGaussian());
            if (now >= hangFrom) {
                hangFrom = Double.MAX_VALUE;
                frame = 100 + r.nextInt(200);
            }
            now += frame;
            // The client reads the mouse once a frame, after its ticks.
            while (nextTick <= now) {
                tick();
                nextTick += 50;
            }
            double p = Math.min(1, (now - turnStart) / turnMs);
            double share = p * p * p * (10 - 15 * p + 6 * p * p);
            mouseX = fromX + (toX - fromX) * share;
            mouseY = fromY + (toY - fromY) * share;
            long x = Math.round(mouseX);
            long y = Math.round(mouseY);
            yaw = (float) (yaw + (x - readX) * (double) (float) (step / 0.15) * 0.15D);
            pitch = (float) Math.max(-90, Math.min(90, pitch + (y - readY) * (double) (float) (step / 0.15) * 0.15D));
            readX = x;
            readY = y;
        }
    }

    private void aim() {
        if (now >= aimUntil) {
            aimUntil = now + 300 + r.nextInt(900);
            goalYaw = cfg.wander * r.nextGaussian();
            goalPitch = r.nextInt(4) == 0 ? cfg.wander / 4 * r.nextGaussian() - (aimPitch - 8) / 4 : 0;
        }
        aimYaw += goalYaw * 0.05;
        aimPitch = Math.max(-20, Math.min(40, aimPitch + goalPitch * 0.05));
    }

    private void tick() {
        tick++;
        if (cfg.wander > 0) {
            aim();
        }
        long nanos = (long) (now * MS) + tick;
        if (use) {
            use(nanos, pitch);
        }
        float p = pitch;
        if (module > 0) {
            if (cfg.moduleShakes) {
                modulePitch = 80 + r.nextFloat() * 10;
            }
            p = towards(sentPitch, modulePitch);
        } else if (cfg.moduleTicks > 0) {
            p = towards(sentPitch, pitch);
        }
        out.clientFlying(nanos, false, 0, 0, 0, yaw != sentYaw || p != sentPitch, yaw, p, true);
        sentYaw = yaw;
        sentPitch = p;
        if (module > 0 && p == modulePitch) {
            if (module == throwAt) {
                use(nanos + 1, modulePitch);
            }
            module--;
        }
    }

    private float towards(float from, float to) {
        return Math.abs(to - from) <= cfg.moduleSpeed ? to : from + (float) (Math.signum(to - from) * cfg.moduleSpeed);
    }

    private void use(long nanos, float itsPitch) {
        use = false;
        if (cfg.named) {
            out.clientUseRotation(nanos, 0, 0, 0, yaw, itsPitch, true);
        }
        out.traceUsedItem(nanos, cfg.item, cfg.data);
        out.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }
}
