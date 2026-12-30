package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * One fireball of {@link Fireballs}: the server's packets about it that the client may not have applied yet, and one
 * {@link FireballState} for each order in which those may have met the client's ticks.
 */
public final class Fireball implements PickTarget {

    static final int MAX_BRANCHES = 8;
    static final int MAX_EVENTS = 8;
    /** The furthest a move or teleport into blocks can lift a fireball: its height plus a fence's 1.5. */
    static final double MAX_LIFT = 2.5D;

    private static final int SPAWN = 0;
    private static final int TELEPORT = 1;
    private static final int MOVE = 2;
    private static final int VELOCITY = 3;
    private static final int POWER = 4;
    private static final int DESTROY = 5;
    /** What a modern server's relative moves count in ({@code VecDeltaCodec}). */
    private static final double DELTA_STEPS = 4096.0D;

    /** How this client moves it. */
    private final Fireballs client;
    boolean active;
    int entityId;
    /** The transaction written before the spawn. */
    private long spawnSeq;
    private int type;
    /** No longer judged: too many branches or pending packets, or no speed in the spawn. */
    private boolean lost;
    /** The viewer hit it in the tick being resolved. */
    private boolean hit;
    private double halfWidth;
    private double height;
    /** The spawn's speed: up to 1.20.6 it makes the acceleration, from 1.21 on it is the motion it spawns with. */
    private double speedX;
    private double speedY;
    private double speedZ;
    /** The skip clock of the branches' fastest state ({@link TrackedPlayer}). */
    private double clock;
    /** The client's {@code serverPos}, or the base of its {@code VecDeltaCodec}, after the last packet written. */
    private double serverX;
    private double serverY;
    private double serverZ;

    // Pending packets in write order; index 0 is the oldest not yet applied by every branch.
    private final int[] eventKind = new int[MAX_EVENTS];
    private final double[] eventA = new double[MAX_EVENTS];
    private final double[] eventB = new double[MAX_EVENTS];
    private final double[] eventC = new double[MAX_EVENTS];
    private final long[] eventSeq = new long[MAX_EVENTS];
    private int events;

    private final FireballState[] states = new FireballState[MAX_BRANCHES];
    private int branches;
    /** Indices of the branches the client shows the fireball in, for {@link PickTarget}. */
    private final int[] visible = new int[MAX_BRANCHES];
    private int visibleCount;
    /** Where it may have been before this span's packets, for a hit in one of the span's skipped ticks. */
    private final Aabb before = new Aabb();
    private boolean hasBefore;
    private final Aabb bounds = new Aabb();

    Fireball(Fireballs client) {
        this.client = client;
        for (int b = 0; b < MAX_BRANCHES; b++) {
            states[b] = new FireballState();
        }
    }

    // ---- the server's packets ----------------------------------------------------------------------------------

    void spawn(int id, int kind, double x, double y, double z, double vx, double vy, double vz, long seq,
               double floor) {
        active = true;
        hit = false;
        spawnSeq = seq;
        entityId = id;
        type = kind;
        boolean large = kind == Fireballs.LARGE;
        halfWidth = large ? (double) (1.0F / 2.0F) : (double) (0.3125F / 2.0F);
        height = large ? (double) 1.0F : (double) 0.3125F;
        speedX = vx;
        speedY = vy;
        speedZ = vz;
        lost = length(vx, vy, vz) == 0.0D && !client.standsWithoutSpeed;
        hasBefore = false;
        events = 0;
        branches = 1;
        states[0].applied = 0;
        states[0].shown = false;
        visibleCount = 0;
        clock = floor;
        serverX = x;
        serverY = y;
        serverZ = z;
        event(SPAWN, x, y, z, seq);
    }

    /** {@code MathHelper.sqrt_double} is a float. */
    private static double length(double x, double y, double z) {
        return (double) (float) Math.sqrt(x * x + y * y + z * z);
    }

    /** {@code base}: the relative moves after it start there. */
    void teleport(double x, double y, double z, boolean base, long seq) {
        if (base) {
            serverX = x;
            serverY = y;
            serverZ = z;
        }
        event(TELEPORT, x, y, z, seq);
    }

    void move(double dx, double dy, double dz, long seq) {
        serverX += dx;
        serverY += dy;
        serverZ += dz;
        event(MOVE, serverX, serverY, serverZ, seq);
    }

    void delta(int dx, int dy, int dz, long seq) {
        serverX = decoded(serverX, dx);
        serverY = decoded(serverY, dy);
        serverZ = decoded(serverZ, dz);
        event(MOVE, serverX, serverY, serverZ, seq);
    }

    /** {@code VecDeltaCodec.decode}: an axis that moves is rounded to 1/4096 first. */
    private static double decoded(double at, int delta) {
        return delta == 0 ? at : (Math.round(at * DELTA_STEPS) + delta) / DELTA_STEPS;
    }

    void velocity(double x, double y, double z, long seq) {
        event(VELOCITY, x, y, z, seq);
    }

    void power(double x, double y, double z, long seq) {
        event(POWER, x, y, z, seq);
    }

    void destroy(long seq) {
        event(DESTROY, 0.0D, 0.0D, 0.0D, seq);
    }

    private void event(int kind, double a, double b, double c, long seq) {
        if (events == MAX_EVENTS) {
            lost = true;
            if (kind != DESTROY) {
                return;
            }
            // Keep the removal: the slot is freed once it is certainly applied.
            events = MAX_EVENTS - 1;
        }
        eventKind[events] = kind;
        eventA[events] = a;
        eventB[events] = b;
        eventC[events] = c;
        eventSeq[events] = seq;
        events++;
    }

    // ---- the client's ticks ------------------------------------------------------------------------------------

    /** {@link Fireballs#beforePick(long, int, double)}. */
    void beforePick(long acked, int skipped, double allowance) {
        int forced = 0;
        while (forced < events && acked > eventSeq[forced]) {
            forced++;
        }
        int possible = forced;
        while (possible < events && acked >= eventSeq[possible]) {
            possible++;
        }
        if (lost) {
            // Only the removal matters now.
            for (int e = 0; e < forced; e++) {
                if (eventKind[e] == DESTROY) {
                    active = false;
                }
            }
            return;
        }
        int optional = optional(skipped, allowance);
        int count = branches;
        hasBefore = false;
        for (int b = 0; b < count; b++) {
            FireballState s = states[b];
            if (optional > 0 && s.shown) {
                s.mayTick(client.flight, optional);
                if (s.applied < forced) {
                    rememberBefore(s);
                }
            }
            while (s.applied < forced) {
                apply(s, s.applied++, optional);
            }
        }
        split(count, possible, optional);
        if (!lost) {
            dedupe();
            compact();
            show();
        }
    }

    /** Each of the first {@code count} branches may also have applied any further run of the possible packets. */
    private void split(int count, int possible, int optional) {
        for (int b = 0; b < count; b++) {
            FireballState base = states[b];
            for (int upTo = base.applied + 1; upTo <= possible; upTo++) {
                if (branches == MAX_BRANCHES) {
                    lost = true;
                    return;
                }
                FireballState next = states[branches++];
                next.copyFrom(base);
                while (next.applied < upTo) {
                    apply(next, next.applied++, optional);
                }
                base = next;
            }
        }
    }

    private void show() {
        visibleCount = 0;
        boolean anyLeft = false;
        for (int b = 0; b < branches; b++) {
            FireballState s = states[b];
            if (s.shown) {
                visible[visibleCount++] = b;
            }
            anyLeft |= s.shown || s.applied < events;
        }
        // False: destroyed in every branch, and nothing more can come for this id.
        active = anyLeft;
    }

    /** How many of the span's {@code skipped} ticks its skip clock still allows; they are taken from it. */
    private int optional(int skipped, double allowance) {
        if (skipped <= 0) {
            return 0;
        }
        int taken = (int) Math.max(0L, Math.min(skipped,
                (long) Math.floor((allowance - clock) / SkippedTicks.TICK_NANOS)));
        clock += taken * (double) SkippedTicks.TICK_NANOS;
        return taken;
    }

    /** {@link Fireballs#optionalTick}. */
    void optionalTick(double allowance) {
        if (lost || optional(1, allowance) == 0) {
            return;
        }
        for (int b = 0; b < branches; b++) {
            if (states[b].shown) {
                states[b].mayTick(client.flight, 1);
            }
        }
    }

    /** {@link Fireballs#settleClock}. */
    void settleClock(double now, double floor) {
        clock = Math.max(Math.min(clock, now), floor);
    }

    private void rememberBefore(FireballState s) {
        s.bounds(halfWidth, height, MAX_LIFT, bounds).expand(s.radius);
        if (hasBefore) {
            before.set(Math.min(before.minX, bounds.minX), Math.min(before.minY, bounds.minY),
                    Math.min(before.minZ, bounds.minZ), Math.max(before.maxX, bounds.maxX),
                    Math.max(before.maxY, bounds.maxY), Math.max(before.maxZ, bounds.maxZ));
        } else {
            before.copyFrom(bounds);
            hasBefore = true;
        }
    }

    /** Applies packet {@code e}; up to {@code optional} of the span's ticks may have followed it. */
    private void apply(FireballState s, int e, int optional) {
        double a = eventA[e];
        double b = eventB[e];
        double c = eventC[e];
        switch (eventKind[e]) {
            case SPAWN:
                appear(s, a, b, c);
                break;
            case TELEPORT:
                s.teleport(client.nearStays, a, b, c);
                s.lifted = client.lifts;
                break;
            case MOVE:
                s.moveTo(a, b, c);
                s.lifted = client.lifts;
                break;
            case VELOCITY:
                s.motion(a, b, c);
                break;
            case POWER:
                if (client.flight == Protocols.FIREBALL_ACCELERATED) {
                    s.acceleration(a, b, c);
                } else {
                    s.power(b == 0.0D && c == 0.0D ? a : Math.sqrt(a * a + b * b + c * c));
                }
                break;
            default:
                s.shown = false;
                break;
        }
        if (optional > 0 && s.shown) {
            s.mayTick(client.flight, optional);
        }
    }

    /**
     * Up to 1.20.6 it starts still and the spawn's speed gives the acceleration ({@code EntityFireball(world, x, y, z,
     * accelX, accelY, accelZ)}), later the speed is its motion ({@code Entity.recreateFromPacket}).
     */
    private void appear(FireballState s, double x, double y, double z) {
        s.shown = true;
        s.lifted = false;
        s.moveTo(x, y, z);
        s.power(FireballState.POWER);
        if (client.flight != Protocols.FIREBALL_ACCELERATED) {
            s.acceleration(0.0D, 0.0D, 0.0D);
            s.motion(speedX, speedY, speedZ);
            return;
        }
        double length = length(speedX, speedY, speedZ);
        s.motion(0.0D, 0.0D, 0.0D);
        if (length == 0.0D) {
            s.acceleration(0.0D, 0.0D, 0.0D);
        } else {
            s.acceleration(speedX / length * 0.1D, speedY / length * 0.1D, speedZ / length * 0.1D);
        }
    }

    private void dedupe() {
        for (int a = 0; a < branches; a++) {
            for (int b = branches - 1; b > a; b--) {
                if (states[a].same(states[b])) {
                    branches--;
                    FireballState free = states[b];
                    states[b] = states[branches];
                    states[branches] = free;
                }
            }
        }
    }

    /** Drops the packets every branch has applied. */
    private void compact() {
        int done = events;
        for (int b = 0; b < branches; b++) {
            done = Math.min(done, states[b].applied);
        }
        if (done == 0) {
            return;
        }
        for (int e = done; e < events; e++) {
            eventKind[e - done] = eventKind[e];
            eventA[e - done] = eventA[e];
            eventB[e - done] = eventB[e];
            eventC[e - done] = eventC[e];
            eventSeq[e - done] = eventSeq[e];
        }
        events -= done;
        for (int b = 0; b < branches; b++) {
            states[b].applied -= done;
        }
    }

    /** {@link Fireballs#advance}. */
    void advance() {
        lost |= hit;
        if (lost) {
            return;
        }
        for (int b = 0; b < branches; b++) {
            if (states[b].shown) {
                states[b].advance(client.flight);
            }
        }
    }

    // ---- what the attacks ask ----------------------------------------------------------------------------------

    /** {@link Fireballs#LARGE}, {@link Fireballs#SMALL} or {@link Fireballs#WITHER_SKULL}. */
    public int type() {
        return type;
    }

    /**
     * Whether the 1.8.9 mouse-over can pick it at all: only a large fireball; {@code EntitySmallFireball} and
     * {@code EntityWitherSkull} return false from {@code canBeCollidedWith}.
     */
    public boolean pickable() {
        return type == Fireballs.LARGE;
    }

    /** The viewer's client hit it: its own copy flies off along the look from this tick on. */
    public void onOwnHit() {
        hit = true;
    }

    /** The viewer hit it already since the last flying packet. */
    public boolean ownHit() {
        return hit;
    }

    /** True once the client may have applied the spawn ({@code acked} reached the transaction before it). */
    public boolean possiblySpawned(long acked) {
        return acked >= spawnSeq;
    }

    /** True while its branches are known ({@link Fireballs}). */
    public boolean judgeable() {
        return !lost;
    }

    /** True if the client may show it at the pick ({@link #beforePick} ran this tick). */
    public boolean possiblyShown() {
        return !lost && branchCount() > 0;
    }

    @Override
    public int branchCount() {
        return hasBefore ? visibleCount + 1 : visibleCount;
    }

    @Override
    public Aabb branchBox(int index, Aabb out) {
        return index == visibleCount ? out.copyFrom(before)
                : states[visible[index]].bounds(halfWidth, height, MAX_LIFT, out);
    }

    @Override
    public double branchRadius(int index) {
        return index == visibleCount ? 0.0D : states[visible[index]].radius;
    }

    @Override
    public boolean lowResolution() {
        return false;
    }

    double branchZ(int index) {
        return states[visible[index]].z();
    }
}
