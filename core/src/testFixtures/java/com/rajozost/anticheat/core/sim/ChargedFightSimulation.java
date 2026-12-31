package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * Two players of a modern server fight with weapons that charge: the one on this connection walks in and out of reach,
 * jumps for critical hits or dives with a mace, and hits by hand ({@link ChargedHand}) or with a triggerbot
 * ({@link Module}); the other walks, strafes, jumps and is knocked back by the hits. The client runs in frames
 * ({@code Minecraft.runTick}): packets, ticks (the pick, the clicks, the moves), then the mouse ({@link HumanHand}).
 * Positions reach it as a modern server sends them, and are shown by its release's rules ({@link ClientEntityView}).
 */
public final class ChargedFightSimulation {

    /** A module that hits for the player. The hand walks, and aims too unless {@link #height} says where. */
    public static final class Module {
        /**
         * An aura: it turns onto the middle of the other player this many blocks above the feet; NaN: the hand aims. A tick
         * closes a share of the angle left, drawn anew from {@link #shareMin} to {@link #shareMax}, turns at most
         * {@link #most} degrees and misses by {@link #wobble} degrees (one standard deviation), {@link #steps}: in whole
         * mouse steps.
         */
        public double height = Double.NaN;
        public double shareMin = 1D;
        public double shareMax = 1D;
        public double most = 360D;
        public double wobble;
        /** Another point for every tick, up to this many blocks beside the middle. */
        public double side;
        public boolean steps = true;
        /** It turns after its own move, right before that is sent, not at the start of the tick. */
        public boolean afterMove;
        /** The hand aims, and the aura turns for the tick of a hit alone (silent): it hits whoever is in reach. */
        public boolean forHits;
        /** Ticks from the first one in which it may hit, drawn anew for each hit. */
        public int minDelay;
        public int maxDelay;
        /** The charge it waits for, or with {@link #timerMax} its own milliseconds from hit to hit instead. */
        public double charge = 1D;
        public double timerMin;
        public double timerMax;
        /** Hits on the way down only (criticals, a mace), or not on the way up. */
        public boolean falling;
        public boolean notRising = true;
        /** Asks the crosshair of the last frame, not of the tick. */
        public boolean frame;
        /** Takes the weapon out for the hit, so many ticks before it, and puts it away as many after; -1: does not. */
        public int swap = -1;
    }

    public static final class Config {
        public long seed;
        public int protocol = Protocols.V1_21_11;
        /** The server's release, before 26.3 (it sends a player's steps); 0: the client's. */
        public int server;
        public double seconds = 300D;
        public double fps = 144D;
        public double hitches = 0.05D;
        public double oneWay = 25D;
        public double jitter = 1.5D;
        /** {@code attack_speed}: 1.6 with a sword, 0.9-1 with an axe, 0.6 with a mace. */
        public double attackSpeed = 1.6D;
        public HumanHand.Skill aim = HumanHand.CORPUS[0];
        public ChargedHand.Skill hand = new ChargedHand.Skill();
        /** Null: the hand clicks. */
        public Module module;
        /** Share of the approaches with a jump, to hit on the way down. */
        public double jumps = 0.3D;
        /** Thrown up by wind charges again and again, to dive on the other player with a mace. */
        public boolean dives;
        /** Share of the time the player keeps out of reach until the weapon is charged (spacing). */
        public double spacing = 0.6D;
    }

    static final double TICK = 50D;
    static final double REACH = 3D;
    static final double EYE = (double) 1.62F;
    private static final double FLOOR = 64D;
    private static final int TARGET = 7;
    private static final int SELF = 1;
    private static final double MS = 1_000_000D;

    /** One player's body. */
    static final class Body {
        double x;
        double y = FLOOR;
        double z;
        double vx;
        double vy;
        double vz;
        boolean ground = true;

        /** A tick's walk towards {@code (dx, dz)}, a unit vector or 0. */
        void step(double dx, double dz, boolean sprint, boolean jump) {
            if (jump && ground) {
                vy = 0.42D;
                vx += sprint ? dx * 0.2D : 0D;
                vz += sprint ? dz * 0.2D : 0D;
            }
            double push = ground ? sprint ? 0.13D : 0.1D : sprint ? 0.026D : 0.02D;
            double friction = ground && !jump ? 0.546D : 0.91D;
            vx += dx * 0.98D * push;
            vz += dz * 0.98D * push;
            x += vx;
            z += vz;
            y += vy;
            ground = y <= FLOOR;
            if (ground) {
                y = FLOOR;
                vy = 0D;
            }
            vy = (vy - 0.08D) * 0.98D;
            vx *= friction;
            vz *= friction;
        }

        void knock(double fromX, double fromZ, double strength) {
            double dx = x - fromX;
            double dz = z - fromZ;
            double d = Math.max(1.0E-3D, Math.sqrt(dx * dx + dz * dz));
            vx = vx / 2D + dx / d * strength;
            vz = vz / 2D + dz / d * strength;
            // It is on the ground until its next move.
            vy = ground ? 0.4D : Math.min(0.4D, vy / 2D + 0.4D);
        }
    }

    private final Config cfg;
    private final Random r;
    private final ConnectionEvents sink;
    private final PriorityQueue<Event> events = new PriorityQueue<>();
    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private long order;
    private double now;
    private double upFree;
    private double downFree;
    private short transaction = -1;

    // The server's side: the other player and what was last sent of it.
    private final Body other = new Body();
    private final double[] sent = new double[3];
    /** Where the player is for the server and, some ticks later, for the other player. */
    private final double[] known = {0D, FLOOR, 0D};
    private final double[][] shown = new double[4][3];
    private long serverTicks;
    private double otherSide;
    private double otherAhead;
    private int otherFor;
    private double otherHitAt = 1_500D;

    // The client.
    private final Body self = new Body();
    private final Body before = new Body();
    private final ClientEntityView view;
    private final double[] viewBefore = new double[3];
    private boolean seen;
    private float yaw;
    private float pitch;
    private float sentYaw;
    private float sentPitch;
    private final double[] sentAt = {0D, FLOOR, 0D};
    private int sinceMoved;
    private double tickDue;
    private double lastTick;
    private double frameAt;
    private final HumanHand mouse;
    private final int[] counts = new int[2];
    private final ChargedHand hand;
    private int strafe = 1;
    private int strafeFor;
    private boolean backsOff;
    private boolean wantsJump;
    private double thrownAt = 1_000D;
    private boolean frameOn;
    /** Ticks since the last attack or miss (the charge), and when that click was. */
    private int ticker = 100;
    private double clickedAt = -1_000D;
    private double timer;
    private int waits = -1;
    private int swapIn = -1;
    private int swapBack = -1;

    private final Aabb box = new Aabb();
    private final Vec3 look = new Vec3();

    public int hits;
    public int misses;

    public ChargedFightSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.r = new Random(cfg.seed * 6997L + 13L);
        this.view = new ClientEntityView(cfg.protocol, server(), false, cfg.seed);
        this.mouse = new HumanHand(cfg.aim, new Random(cfg.seed * 31L + 5L));
        this.hand = new ChargedHand(cfg.hand, new Random(cfg.seed * 17L + 3L));
        other.z = 6D;
    }

    // ---- network ---------------------------------------------------------------------------------------------------

    private long nanos() {
        return (long) ((now + 1000D) * MS);
    }

    private void at(double time, Runnable what) {
        events.add(new Event(time, order++, what));
    }

    private double late() {
        return cfg.oneWay - cfg.jitter * Math.log(1D - r.nextDouble());
    }

    private void up(Runnable what) {
        upFree = Math.max(upFree + 0.001D, now + late());
        at(upFree, what);
    }

    private int server() {
        return cfg.server == 0 ? cfg.protocol : cfg.server;
    }

    private boolean ends() {
        return Protocols.sendsTickEnd(cfg.protocol);
    }

    public void run() {
        sink.serverVersion(nanos(), server());
        sink.clientVersion(nanos(), cfg.protocol);
        if (ends()) {
            sink.clientTickEnd(nanos());
            sink.clientInput(nanos(), InputKeys.STATE);
        }
        sink.serverJoinGame(nanos(), SELF);
        sink.serverEntityAttribute(nanos(), SELF, ConnectionEvents.ATTRIBUTE_ATTACK_SPEED, cfg.attackSpeed);
        sink.serverTeleport(nanos(), 1, 0D, FLOOR, 0D, 0D, 0D, 0D, 0F, 0F, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, 0D, FLOOR, 0D, true, 0F, 0F, false);
        now = 1D;
        tickDue = 2D + r.nextDouble() * TICK;
        at(2D + r.nextDouble() * TICK, this::serverTick);
        at(tickDue, this::frame);
        while (!events.isEmpty() && events.peek().time < cfg.seconds * 1000D) {
            Event e = events.poll();
            now = Math.max(now, e.time);
            e.what.run();
        }
    }

    // ---- the server and the other player ---------------------------------------------------------------------------

    private void serverTick() {
        at(now + TICK, this::serverTick);
        serverTicks++;
        otherMoves();
        downFree = Math.max(downFree + 0.001D, now + late());
        asks();
        if (serverTicks == 3L) {
            place(sent, other);
            double[] p = sent.clone();
            sink.serverEntitySpawn(nanos(), TARGET, -1, p[0], p[1], p[2]);
            at(downFree, () -> inbox.add(() -> {
                view.spawnAt(p[0], p[1], p[2]);
                place(viewBefore, p);
                seen = true;
            }));
        } else if (serverTicks > 3L && serverTicks % 2L == 0L) {
            long dx = delta(0, other.x);
            long dy = delta(1, other.y);
            long dz = delta(2, other.z);
            if (dx != 0L || dy != 0L || dz != 0L) {
                sink.serverEntityDelta(nanos(), TARGET, (int) dx, (int) dy, (int) dz, other.ground);
                at(downFree, () -> inbox.add(() -> view.delta(dx, dy, dz)));
                asks();
            }
        }
    }

    /** A transaction, as one goes before and after a tick's moves in the same flush. */
    private void asks() {
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        sink.serverTransaction(nanos(), 0, id, false);
        at(downFree, () -> inbox.add(() -> up(() -> sink.clientTransaction(nanos(), 0, id, true))));
    }

    /** {@code VecDeltaCodec}: the move from what the client has, in 1/4096 block. */
    private long delta(int axis, double to) {
        long base = Math.round(sent[axis] * 4096D);
        long d = Math.round(to * 4096D) - base;
        if (d != 0L) {
            sent[axis] = (base + d) / 4096D;
        }
        return d;
    }

    private static void place(double[] to, Body b) {
        to[0] = b.x;
        to[1] = b.y;
        to[2] = b.z;
    }

    private static void place(double[] to, double[] from) {
        System.arraycopy(from, 0, to, 0, 3);
    }

    private void otherMoves() {
        double[] at = shown[(int) (serverTicks % shown.length)];
        double dx = at[0] - other.x;
        double dz = at[2] - other.z;
        place(at, known);
        double d = Math.max(0.01D, Math.sqrt(dx * dx + dz * dz));
        if (--otherFor <= 0) {
            otherFor = 4 + r.nextInt(16);
            otherAhead = r.nextDouble() < 0.6D ? 1D : r.nextDouble() < 0.6D ? -1D : 0D;
            otherSide = r.nextInt(3) - 1D;
        }
        double ahead = d > 6D ? 1D : d < 1.2D ? -1D : otherAhead;
        double mx = dx / d * ahead - dz / d * otherSide;
        double mz = dz / d * ahead + dx / d * otherSide;
        double m = Math.max(1D, Math.sqrt(mx * mx + mz * mz));
        other.step(mx / m, mz / m, ahead > 0D, r.nextDouble() < 0.03D);
        if (d < 3.2D && now > otherHitAt && r.nextDouble() < 0.15D) {
            otherHitAt = now + 625D + r.nextInt(900);
            double fromX = other.x;
            double fromZ = other.z;
            at(now + late(), () -> inbox.add(() -> self.knock(fromX, fromZ, 0.5D)));
        }
    }

    // ---- the client ------------------------------------------------------------------------------------------------

    private void frame() {
        double length = 1000D / cfg.fps * Math.max(0.2D, 1D + 0.1D * r.nextGaussian());
        if (r.nextDouble() < cfg.hitches * length / 1000D) {
            length += 40D + r.nextInt(120);
        }
        double dt = Math.max(0.1D, now - frameAt);
        frameAt = now;
        at(now + length, this::frame);
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        for (int ticks = 0; tickDue <= now && ticks < 10; ticks++) {
            lastTick = tickDue;
            tickDue += TICK;
            tick();
        }
        tickDue = Math.max(tickDue, now - TICK);
        if (!seen) {
            return;
        }
        double part = Math.min(1D, (now - lastTick) / TICK);
        double ex = before.x + (self.x - before.x) * part;
        double ey = before.y + (self.y - before.y) * part + EYE;
        double ez = before.z + (self.z - before.z) * part;
        double tx = viewBefore[0] + (view.x - viewBefore[0]) * part;
        double ty = viewBefore[1] + (view.y - viewBefore[1]) * part;
        double tz = viewBefore[2] + (view.z - viewBefore[2]) * part;
        double flat = Math.sqrt((tx - ex) * (tx - ex) + (tz - ez) * (tz - ez));
        double step = cfg.aim.stepDeg();
        mouse.frame(now, dt, Math.toDegrees(Math.atan2(ex - tx, tz - ez)),
                -Math.toDegrees(Math.atan2(ty + 1.1D - ey, flat)), yaw, pitch, step, counts);
        if (!aims() || cfg.module.forHits) {
            yaw += (float) (counts[0] * step);
            pitch = (float) Math.max(-90D, Math.min(90D, pitch - counts[1] * step));
        }
        frameOn = pick(ex, ey, ez, tx, ty, tz) <= REACH;
        if (cfg.module == null) {
            hand.frame(now, ex, ey, ez, tx, ty, tz, yaw, pitch, now - clickedAt, 20_000D / cfg.attackSpeed / 20D,
                    self.ground, self.vy, cfg.dives);
        }
    }

    private double pick(double ex, double ey, double ez, double tx, double ty, double tz) {
        LookVector.variant(Protocols.lookFormula(cfg.protocol), 0, yaw, pitch, look);
        box.set(tx - 0.3D, ty, tz - 0.3D, tx + 0.3D, ty + 1.8D, tz + 0.3D);
        return Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box);
    }

    private boolean aims() {
        return cfg.module != null && cfg.module.height == cfg.module.height;
    }

    /** The aura's turn. */
    private void turn(Module m) {
        double dx = view.x - self.x;
        double dz = view.z - self.z;
        double far = Math.sqrt(dx * dx + dz * dz);
        double beside = Math.atan2(m.side * (2D * r.nextDouble() - 1D), far);
        double wrongYaw = Math.IEEEremainder(Math.toDegrees(Math.atan2(-dx, dz) + beside) - yaw, 360D);
        double wrongPitch = Math.toDegrees(Math.atan2(self.y + EYE - view.y - m.height, far)) - pitch;
        double share = m.shareMin + r.nextDouble() * (m.shareMax - m.shareMin);
        double turn = Math.hypot(wrongYaw, wrongPitch) * share;
        share *= turn > m.most ? m.most / turn : 1D;
        yaw += (float) whole(m, wrongYaw * share + m.wobble * r.nextGaussian());
        pitch = (float) Math.max(-90D, Math.min(90D, pitch + whole(m, wrongPitch * share + m.wobble * r.nextGaussian())));
    }

    private double whole(Module m, double turn) {
        double step = cfg.aim.stepDeg();
        return m.steps ? Math.round(turn / step) * step : turn;
    }

    private void tick() {
        float handYaw = yaw;
        float handPitch = pitch;
        int hadHit = hits;
        if (seen && aims() && !cfg.module.afterMove) {
            turn(cfg.module);
        }
        boolean on = seen && pick(self.x, self.y + EYE, self.z, view.x, view.y, view.z) <= REACH;
        if (cfg.module != null) {
            trigger(cfg.module, cfg.module.frame ? frameOn && on : on);
        } else {
            for (int clicks = hand.pressed(now); clicks > 0; clicks--) {
                click(on);
                if (!on) {
                    break; // missTime
                }
            }
        }
        if (aims() && cfg.module.forHits && hits == hadHit) {
            yaw = handYaw;
            pitch = handPitch;
        }
        ticker++;
        place(viewBefore, new double[] {view.x, view.y, view.z});
        moves();
        if (seen && aims() && cfg.module.afterMove) {
            turn(cfg.module);
        }
        if (seen) {
            view.tick();
        }
        send();
        if (aims() && cfg.module.forHits) {
            yaw = handYaw;
            pitch = handPitch;
        }
    }

    private void trigger(Module m, boolean on) {
        if (swapBack >= 0 && swapBack-- == 0) {
            up(() -> sink.clientHeldItemChange(nanos(), 0));
        }
        if (swapIn >= 0) {
            if (swapIn-- == 0 && on) {
                click(true);
                swapBack = m.swap;
            }
            return;
        }
        boolean ready = m.timerMax > 0D ? now - clickedAt >= timer : (ticker + 0D) * cfg.attackSpeed / 20D >= m.charge;
        boolean state = !m.falling && self.ground || !self.ground && (self.vy < -0.08D || !m.falling && !m.notRising);
        if (!on || !ready && !(cfg.dives && self.vy < -0.5D && ticker > 10) || !state) {
            waits = -1;
            return;
        }
        waits = waits < 0 ? m.minDelay + r.nextInt(m.maxDelay - m.minDelay + 1) : waits;
        if (waits-- > 0) {
            return;
        }
        waits = -1;
        timer = m.timerMin + r.nextDouble() * (m.timerMax - m.timerMin);
        if (m.swap >= 0) {
            up(() -> sink.clientHeldItemChange(nanos(), 1));
            if (m.swap > 0) {
                swapIn = m.swap - 1;
                return;
            }
            swapBack = 0;
        }
        click(true);
    }

    private void click(boolean hit) {
        ticker = 0;
        clickedAt = now;
        backsOff = r.nextDouble() < cfg.spacing;
        wantsJump = r.nextDouble() < cfg.jumps;
        hits += hit ? 1 : 0;
        misses += hit ? 0 : 1;
        boolean smash = self.vy < -0.5D;
        up(() -> {
            if (hit) {
                sink.clientAttack(nanos(), TARGET);
                other.knock(known[0], known[2], smash ? 0.9D : 0.6D);
            }
            sink.clientSwing(nanos());
        });
        if (hit && cfg.dives && self.vy < -0.5D) {
            self.vy = 0.01D;
        }
    }

    private void moves() {
        before.x = self.x;
        before.y = self.y;
        before.z = self.z;
        double dx = view.x - self.x;
        double dz = view.z - self.z;
        double d = Math.max(0.01D, Math.sqrt(dx * dx + dz * dz));
        if (--strafeFor <= 0) {
            strafeFor = 5 + r.nextInt(18);
            strafe = r.nextInt(3) - 1;
        }
        boolean charged = ticker >= 20D / cfg.attackSpeed - 4D;
        double ahead = cfg.dives ? d > 0.8D ? 1D : 0D : backsOff && !charged ? d < 3.6D ? -1D : 0D : d > 1.5D ? 1D : 0D;
        double side = cfg.dives && !self.ground ? 0D : strafe;
        double mx = dx / d * ahead - dz / d * side;
        double mz = dz / d * ahead + dx / d * side;
        double m = Math.max(1D, Math.sqrt(mx * mx + mz * mz));
        if (cfg.dives && self.ground && now > thrownAt && d < 7D) {
            thrownAt = now + 1_500D + r.nextInt(1_500);
            self.vy = 0.9D + r.nextDouble() * 0.8D;
            self.ground = false;
        }
        boolean jump = !cfg.dives && wantsJump && charged && self.ground && d < 4.6D;
        wantsJump &= !jump;
        self.step(mx / m, mz / m, ahead > 0D, jump);
    }

    /** {@code LocalPlayer.sendPosition}. */
    private void send() {
        double mx = self.x - sentAt[0];
        double my = self.y - sentAt[1];
        double mz = self.z - sentAt[2];
        double least = Protocols.movementThreshold(cfg.protocol);
        boolean hasPos = mx * mx + my * my + mz * mz > least * least || ++sinceMoved >= 20;
        boolean hasLook = yaw != sentYaw || pitch != sentPitch;
        if (hasPos) {
            place(sentAt, self);
            sinceMoved = 0;
        }
        sentYaw = yaw;
        sentPitch = pitch;
        double px = self.x;
        double py = self.y;
        double pz = self.z;
        float w = yaw;
        float p = pitch;
        boolean ground = self.ground;
        if (hasPos || hasLook || ends()) {
            up(() -> {
                sink.clientFlying(nanos(), hasPos, px, py, pz, hasLook, w, p, ground);
                if (hasPos) {
                    known[0] = px;
                    known[1] = py;
                    known[2] = pz;
                }
                if (ends()) {
                    sink.clientTickDone(nanos());
                }
            });
        }
    }

    private static final class Event implements Comparable<Event> {
        private final double time;
        private final long order;
        private final Runnable what;

        Event(double time, long order, Runnable what) {
            this.time = time;
            this.order = order;
            this.what = what;
        }

        @Override
        public int compareTo(Event o) {
            int c = Double.compare(time, o.time);
            return c != 0 ? c : Long.compare(order, o.order);
        }
    }
}
