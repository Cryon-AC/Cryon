package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.SpecialMotion;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * Two players of a modern server fight on elytra, with rockets, in the open air. The one on this connection flies after
 * the other by hand ({@link HumanHand}) or lets a module turn it ({@link Module}); the other flies past it, away from it
 * and around it. Both move by the release's own flight ({@link SpecialMotion}). The client runs in frames: packets, ticks,
 * then the mouse; positions reach it as a modern server sends them ({@link ClientEntityView}).
 */
public final class GlideFightSimulation {

    /** A module that aims for the player: its rotation is the one it flies by. */
    public static final class Module {
        /** Ticks of the other player's motion it aims ahead, drawn anew each tick. */
        public double leadMin;
        public double leadMax;
        /** Blocks its point is off, each way at random. */
        public double noise;
        /** Share of the angle it closes in a tick, and the most degrees. */
        public double share = 1D;
        public double most = 180D;
        /** Aims from the feet, not from the eyes. */
        public boolean feet;
        /** Turns by whole counts of the mouse. */
        public boolean counts;
        /** Aims after the player's move of the tick, not before it. */
        public boolean late;
        /** Aims only at an opponent this near, else the hand does. */
        public double range = 64D;
    }

    public static final class Config {
        public long seed;
        public int protocol = Protocols.V1_21_11;
        public double seconds = 300D;
        public double fps = 144D;
        public double hitches = 0.05D;
        public double oneWay = 25D;
        public double jitter = 1.5D;
        public HumanHand.Skill aim = HumanHand.CORPUS[0];
        /** Null: the hand aims. */
        public Module module;
        /** Share of the time the hand looks at the other player, not at where it wants to fly. */
        public double follows = 0.8D;
        /** Ticks of the opponent's motion the hand aims ahead. */
        public double lead;
        /** How far a turn of the other player goes in a tick at most, degrees. */
        public double otherTurn = 12D;
        /** The other player flies round and round instead, by so many degrees a tick. */
        public double circles;
        /** The other player walks about instead, and does not fly at all. */
        public boolean walks;
    }

    private static final double TICK = 50D;
    private static final double EYE = (double) 0.4F;
    private static final int TARGET = 7;
    private static final int SELF = 1;
    private static final double MS = 1_000_000D;
    private static final double START_Y = 200D;

    /** One player in flight. */
    private static final class Flyer {
        private final SpecialMotion motion = new SpecialMotion();
        private double x;
        private double y = START_Y;
        private double z;
        private double beforeX;
        private double beforeY = START_Y;
        private double beforeZ;
        private float yaw;
        private float pitch;
        private int rocket;

        private void tick(int protocol) {
            beforeX = x;
            beforeY = y;
            beforeZ = z;
            motion.glide(protocol, 0, yaw, pitch, SpecialMotion.GRAVITY);
            x += motion.motionX;
            y += motion.motionY;
            z += motion.motionZ;
            if (rocket > 0) {
                rocket--;
                motion.firework(protocol, 0, yaw, pitch);
            }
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

    private final Flyer other = new Flyer();
    private final double[] sent = new double[3];
    private long serverTicks;
    /** Where the other player flies, relative to this one, and for how many ticks. */
    private final double[] course = new double[3];
    private int courseFor;

    private final Flyer self = new Flyer();
    private final ClientEntityView view;
    private final double[] viewBefore = new double[3];
    private boolean seen;
    private double tickDue;
    private double lastTick;
    private double frameAt;
    private final HumanHand mouse;
    private final int[] counts = new int[2];
    /** Whether the hand looks at the other player, or else at a point beside it, for how long. */
    private boolean follows = true;
    private double followsUntil;
    private final double[] beside = new double[3];
    private float sentYaw;
    private float sentPitch;

    public GlideFightSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.r = new Random(cfg.seed * 6997L + 17L);
        this.view = new ClientEntityView(cfg.protocol, cfg.protocol, false, cfg.seed);
        this.mouse = new HumanHand(cfg.aim, new Random(cfg.seed * 31L + 7L));
        other.z = 40D;
        other.yaw = 180F;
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

    private boolean ends() {
        return Protocols.sendsTickEnd(cfg.protocol);
    }

    public void run() {
        sink.serverVersion(nanos(), cfg.protocol);
        sink.clientVersion(nanos(), cfg.protocol);
        if (ends()) {
            sink.clientTickEnd(nanos());
            sink.clientInput(nanos(), InputKeys.STATE);
        }
        sink.serverJoinGame(nanos(), SELF);
        sink.serverTeleport(nanos(), 1, 0D, START_Y, 0D, 0D, 0D, 0D, 0F, 0F, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, 0D, START_Y, 0D, true, 0F, 0F, false);
        sink.clientEntityAction(nanos() + 2, ConnectionEvents.ACTION_START_GLIDING);
        sink.serverSelfFlags(nanos() + 3, ConnectionEvents.FLAG_GLIDING);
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
        otherFlies();
        downFree = Math.max(downFree + 0.001D, now + late());
        asks();
        if (serverTicks == 3L) {
            place(sent, other);
            double[] p = sent.clone();
            sink.serverEntitySpawn(nanos(), TARGET, -1, p[0], p[1], p[2]);
            if (!cfg.walks) {
                sink.serverEntityPose(nanos(), TARGET, ConnectionEvents.POSE_FALL_FLYING);
            }
            at(downFree, () -> inbox.add(() -> {
                view.spawnAt(p[0], p[1], p[2]);
                System.arraycopy(p, 0, viewBefore, 0, 3);
                seen = true;
            }));
        } else if (serverTicks > 3L && serverTicks % 2L == 0L) {
            long dx = delta(0, other.x);
            long dy = delta(1, other.y);
            long dz = delta(2, other.z);
            sink.serverEntityDelta(nanos(), TARGET, (int) dx, (int) dy, (int) dz, false);
            at(downFree, () -> inbox.add(() -> view.delta(dx, dy, dz)));
            asks();
        }
    }

    private void asks() {
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        sink.serverTransaction(nanos(), 0, id, false);
        at(downFree, () -> inbox.add(() -> up(() -> sink.clientTransaction(nanos(), 0, id, true))));
    }

    private long delta(int axis, double to) {
        long base = Math.round(sent[axis] * 4096D);
        long d = Math.round(to * 4096D) - base;
        sent[axis] = (base + d) / 4096D;
        return d;
    }

    private static void place(double[] to, Flyer f) {
        to[0] = f.x;
        to[1] = f.y;
        to[2] = f.z;
    }

    /** At the player and past it, around it, or away. */
    private void otherFlies() {
        if (cfg.walks) {
            otherWalks();
            return;
        }
        if (--courseFor <= 0) {
            courseFor = 15 + r.nextInt(50);
            double wide = r.nextDouble() < 0.6D ? 3D : 25D;
            for (int i = 0; i < 3; i++) {
                course[i] = (r.nextDouble() - 0.5D) * 2D * wide * (i == 1 ? 0.6D : 1D);
            }
        }
        double dx = self.x + course[0] - other.x;
        double dy = self.y + course[1] - other.y;
        double dz = self.z + course[2] - other.z;
        if (cfg.circles != 0D) {
            other.yaw += (float) cfg.circles;
            other.pitch = other.y < self.y ? -20F : 20F;
        } else {
            turn(other, dx, dy, dz, cfg.otherTurn, 1D);
        }
        rockets(other, r.nextDouble() < 0.05D);
        other.tick(cfg.protocol);
    }

    private void otherWalks() {
        if (--courseFor <= 0) {
            courseFor = 5 + r.nextInt(30);
            double way = r.nextDouble() * 2D * Math.PI;
            course[0] = Math.sin(way) * 0.28D;
            course[2] = Math.cos(way) * 0.28D;
        }
        other.x += course[0];
        other.z += course[2];
    }

    /** One burns 20 to 40 ticks. */
    private void rockets(Flyer f, boolean wants) {
        if (f.rocket == 0 && wants) {
            f.rocket = 20 + r.nextInt(20);
        }
    }

    /** Turns {@code f} towards a direction, by so much of the way and at most {@code most} degrees. */
    private static void turn(Flyer f, double dx, double dy, double dz, double most, double share) {
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        double byYaw = wrap(yaw - f.yaw) * share;
        double byPitch = (pitch - f.pitch) * share;
        f.yaw += (float) Math.max(-most, Math.min(most, byYaw));
        f.pitch = (float) Math.max(-90D, Math.min(90D, f.pitch + Math.max(-most, Math.min(most, byPitch))));
    }

    private static double wrap(double degrees) {
        double d = degrees % 360D;
        return d >= 180D ? d - 360D : d < -180D ? d + 360D : d;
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
        if (seen && !aims()) {
            hand(dt);
        }
    }

    private void hand(double dt) {
        if (now > followsUntil) {
            follows = r.nextDouble() < cfg.follows;
            followsUntil = now + 600D + r.nextInt(2500);
            for (int i = 0; i < 3; i++) {
                beside[i] = (r.nextDouble() - 0.5D) * 40D;
            }
        }
        double part = Math.min(1D, (now - lastTick) / TICK);
        double dx = viewBefore[0] + (view.x - viewBefore[0]) * (part + cfg.lead) + (follows ? 0D : beside[0])
                - self.beforeX - (self.x - self.beforeX) * part;
        double dy = viewBefore[1] + (view.y - viewBefore[1]) * (part + cfg.lead) + (follows ? 0D : beside[1])
                - self.beforeY - (self.y - self.beforeY) * part - EYE + 0.3D;
        double dz = viewBefore[2] + (view.z - viewBefore[2]) * (part + cfg.lead) + (follows ? 0D : beside[2])
                - self.beforeZ - (self.z - self.beforeZ) * part;
        double step = cfg.aim.stepDeg();
        mouse.frame(now, dt, Math.toDegrees(Math.atan2(-dx, dz)),
                -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))), self.yaw, self.pitch, step, counts);
        self.yaw += (float) (counts[0] * step);
        self.pitch = (float) Math.max(-90D, Math.min(90D, self.pitch - counts[1] * step));
    }

    /** The module has the opponent. */
    private boolean aims() {
        if (cfg.module == null || !seen) {
            return false;
        }
        double dx = view.x - self.x;
        double dy = view.y - self.y;
        double dz = view.z - self.z;
        return dx * dx + dy * dy + dz * dz <= cfg.module.range * cfg.module.range;
    }

    private void aim(Module m) {
        double lead = m.leadMin + r.nextDouble() * (m.leadMax - m.leadMin);
        double dx = view.x + (view.x - viewBefore[0]) * lead + off(m) - self.x;
        double dy = view.y + 0.4D + (view.y - viewBefore[1]) * lead + off(m) - self.y - (m.feet ? 0D : EYE);
        double dz = view.z + (view.z - viewBefore[2]) * lead + off(m) - self.z;
        float yaw = self.yaw;
        float pitch = self.pitch;
        turn(self, dx, dy, dz, m.most, m.share);
        if (m.counts) {
            double step = cfg.aim.stepDeg();
            self.yaw = yaw + (float) (Math.round((self.yaw - yaw) / step) * step);
            self.pitch = Math.max(-90F, Math.min(90F, pitch + (float) (Math.round((self.pitch - pitch) / step) * step)));
        }
    }

    private double off(Module m) {
        return (r.nextDouble() * 2D - 1D) * m.noise;
    }

    private void tick() {
        boolean aims = aims();
        if (aims && !cfg.module.late) {
            aim(cfg.module);
        }
        rockets(self, r.nextDouble() < 0.06D);
        self.tick(cfg.protocol);
        if (aims && cfg.module.late) {
            aim(cfg.module);
        }
        viewBefore[0] = view.x;
        viewBefore[1] = view.y;
        viewBefore[2] = view.z;
        if (seen) {
            view.tick();
        }
        double x = self.x;
        double y = self.y;
        double z = self.z;
        float yaw = self.yaw;
        float pitch = self.pitch;
        boolean look = yaw != sentYaw || pitch != sentPitch;
        sentYaw = yaw;
        sentPitch = pitch;
        up(() -> {
            sink.clientFlying(nanos(), true, x, y, z, look, yaw, pitch, false);
            if (ends()) {
                sink.clientTickDone(nanos());
            }
        });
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
