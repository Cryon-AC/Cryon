package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * The fireballs one viewer's client shows ({@code S0E} object types 63, 64 and 66), as the 1.8.9 client moves them:
 * {@code NetHandlerPlayClient} sets the position from the spawn, every relative move and every teleport (one within
 * 1/32 of the current position, 1/64 in height, is ignored), the motion from {@code S12}, and the acceleration once
 * from the spawn's speed (normalised to 0.1); {@code EntityFireball.onUpdate} then adds the motion to the position
 * each client tick, adds the acceleration to the motion and multiplies it by 0.95F.
 * <p>
 * The client applies a server packet at the start of a frame, before that frame's ticks. A packet written after
 * transaction {@code s} is certainly applied once a later one is answered, possibly once {@code s} is, never before:
 * each fireball keeps one branch per order in which its pending packets may have met the client's ticks (at most
 * {@value #MAX_BRANCHES}; beyond that, or {@value #MAX_EVENTS} unapplied packets, it is no longer judged). Bounded:
 * at most {@value #MAX_FIREBALLS} fireballs, each slot allocated at its first use and then reused. Owned by the
 * connection's thread.
 * <p>
 * The client deflects a fireball itself when it hits it ({@code EntityFireball.attackEntityFrom} has no
 * {@code isRemote} test), along a look only it knows exactly: after the tick of the viewer's own hit it is no longer
 * judged. {@code Entity.setPositionAndRotation2} lifts a fireball that overlaps a block onto the highest one it touches
 * after a move or teleport (a block starting below its top, at most 1.5 high: under {@value #MAX_LIFT}); the blocks are
 * not known here, so the box reaches that much higher from then on, which only favours the player. Not modelled: water
 * (motion factor 0.8, currents). A fireball spawned without a shooter has no speed in its spawn packet and a NaN
 * acceleration on the client; it is not judged (1.16+ clients give it none: only packets move it).
 * <p>
 * Newer releases ({@link #setVersion}, {@code docs/CLIENT-1.9.md}) differ in the flight ({@link Protocols#fireballFlight})
 * and in what a packet does to the position ({@link Protocols#nearTeleportStays}, {@link Protocols#rotationOnly}); none
 * lifts a fireball out of a block. Two things are known only within limits there, so a branch is the box of the
 * positions the fireball may have, with its slowest and its fastest motion:
 * <ul>
 *   <li>a tick the client may have run without a flying packet ({@link SkippedTicks}) may have moved it or not;</li>
 *   <li>a 1.21.2+ client stops its own copy where its path meets a block or an entity
 *       ({@code ProjectileUtil.getHitResultOnMoveVector}); neither is known here, so it may be anywhere on its path
 *       since the last packet that set its position (the server's tracker: every 10 ticks).</li>
 * </ul>
 * On each axis the motion runs steadily towards its final speed and a tick keeps the order of two positions and of two
 * motions, so every state between the two ends stays between them.
 */
public final class Fireballs {

    /** {@code S0E} object types (1.8 {@code EntityTrackerEntry.createSpawnPacket}). */
    public static final int LARGE = 63;
    public static final int SMALL = 64;
    public static final int WITHER_SKULL = 66;
    /** {@code EntityFireball.getCollisionBorderSize}, the pick border of every fireball. */
    public static final double PICK_BORDER = (double) 1.0F;
    static final int MAX_FIREBALLS = 16;
    static final int MAX_BRANCHES = 8;
    static final int MAX_EVENTS = 8;
    /** The furthest a move or teleport into blocks can lift a fireball: its height plus a fence's 1.5. */
    static final double MAX_LIFT = 2.5D;
    /** {@code handleEntityTeleport} keeps a position this close (half of it in height). */
    private static final double NEAR = 0.03125D;

    private static final int SPAWN = 0;
    private static final int TELEPORT = 1;
    private static final int MOVE = 2;
    private static final int VELOCITY = 3;
    private static final int DESTROY = 4;
    private static final double MOTION_FACTOR = (double) 0.95F;
    private static final double SAME = 1.0e-9D;
    /** {@code Vec3.normalize}: a shorter vector becomes zero (1.21-1.21.1, then 1.21.2+). */
    private static final double SHORTEST_1_21 = 1.0E-4D;
    private static final double SHORTEST = (double) 1.0E-5F;

    private final Fireball[] slots = new Fireball[MAX_FIREBALLS];
    /** Slots in use from the front (allocated), and fireballs tracked now. */
    private int allocated;
    private int size;

    // The client's release (setVersion).
    private int flight = Protocols.FIREBALL_ACCELERATED;
    private boolean lifts = true;
    private boolean nearStays = true;
    private boolean rotationResets = true;
    private boolean standsWithoutSpeed;
    private boolean lowPrecision;

    /**
     * The client's release: how it moves a fireball by itself and by packets. Fireballs it was shown before the release
     * was known (ViaVersion on a proxy) are no longer followed.
     */
    public void setVersion(int protocol) {
        clear();
        flight = Protocols.fireballFlight(protocol);
        lifts = !Protocols.newerThan18(protocol);
        nearStays = Protocols.nearTeleportStays(protocol);
        rotationResets = Protocols.rotationOnly(protocol) == Protocols.ROTATION_TO_SERVER;
        standsWithoutSpeed = protocol >= Protocols.V1_16;
        lowPrecision = Protocols.lowPrecisionVelocity(protocol);
    }

    /** One of the 1.8 fireball object types. */
    public static boolean isFireball(int type) {
        return type == LARGE || type == SMALL || type == WITHER_SKULL;
    }

    /** The tracked fireball with this entity id, or null. */
    public Fireball get(int entityId) {
        if (size == 0) {
            return null;
        }
        for (int i = 0; i < allocated; i++) {
            if (slots[i].active && slots[i].entityId == entityId) {
                return slots[i];
            }
        }
        return null;
    }

    /** True while any fireball is tracked. */
    public boolean any() {
        return size > 0;
    }

    /**
     * {@code S0E} for a fireball: {@code speed*} are the packet's shorts ({@code accelerationX * 8000}), all 0 when it
     * carried none. Written after transaction {@code seq}.
     */
    public void onSpawn(int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX, int speedY, int speedZ,
                        long seq) {
        onSpawn(entityId, type, fixedX, fixedY, fixedZ, speedX, speedY, speedZ, seq, 0.0D);
    }

    /**
     * {@link #onSpawn(int, int, int, int, int, int, int, int, long)} for a client that skips idle ticks: its skip clock
     * starts at {@code floor} ({@link SkippedTicks#floor}), since the ticks it ran before the spawn did not move it.
     */
    public void onSpawn(int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX, int speedY, int speedZ,
                        long seq, double floor) {
        Fireball f = get(entityId);
        if (f == null) {
            f = free();
            if (f == null) {
                return;
            }
            size++;
        }
        f.start(this, entityId, type, speedX, speedY, speedZ, seq);
        f.clock = floor;
        f.serverX = fixedX;
        f.serverY = fixedY;
        f.serverZ = fixedZ;
        f.event(SPAWN, fixedX, fixedY, fixedZ, seq);
    }

    private Fireball free() {
        for (int i = 0; i < allocated; i++) {
            if (!slots[i].active) {
                return slots[i];
            }
        }
        return allocated == MAX_FIREBALLS ? null : (slots[allocated++] = new Fireball());
    }

    /** {@code S18}: the client sets {@code serverPos} and moves there unless it is already within 1/32 (1/64 high). */
    public void onTeleport(int entityId, int fixedX, int fixedY, int fixedZ, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.serverX = fixedX;
            f.serverY = fixedY;
            f.serverZ = fixedZ;
            f.event(TELEPORT, fixedX, fixedY, fixedZ, seq);
        }
    }

    /** {@code S15}/{@code S16}/{@code S17}: {@code serverPos} grows by the delta and the client moves there. */
    public void onMove(int entityId, int deltaX, int deltaY, int deltaZ, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.serverX += deltaX;
            f.serverY += deltaY;
            f.serverZ += deltaZ;
            f.event(MOVE, f.serverX, f.serverY, f.serverZ, seq);
        }
    }

    /**
     * {@code S16}: up to 1.14.4 the client puts it at the server's position ({@code handleEntityMovement} with no
     * delta), as a move of 0 does; later releases only turn it.
     */
    public void onRotation(int entityId, long seq) {
        if (rotationResets) {
            onMove(entityId, 0, 0, 0, seq);
        }
    }

    /** {@code S12}: the motion becomes {@code vel / 8000}. */
    public void onVelocity(int entityId, int velX, int velY, int velZ, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.event(VELOCITY, velX, velY, velZ, seq);
        }
    }

    /** {@code S13}: removed from the client's world when applied. */
    public void onDestroy(int entityId, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.event(DESTROY, 0, 0, 0, seq);
        }
    }

    /** A respawn or join: the client's world may be a new one; every fireball is forgotten. */
    public void clear() {
        for (int i = 0; i < allocated; i++) {
            slots[i].active = false;
        }
        size = 0;
    }

    /**
     * At the flying packet that ends a client tick, before its attacks are resolved: every branch applies the packets
     * the client has certainly applied since ({@code acked} is beyond their transaction), and splits for those it may
     * have ({@code acked} is their transaction).
     */
    public void beforePick(long acked) {
        beforePick(acked, 0, 0.0D);
    }

    /**
     * {@link #beforePick(long)} for a client that may have run {@code skipped} ticks without a flying packet since its
     * last one, each before or after any of the packets applied since; {@code allowance} bounds them over several flying
     * packets as it does for an entity's branches ({@link SkippedTicks#allowance}).
     */
    public void beforePick(long acked, int skipped, double allowance) {
        if (size == 0) {
            return;
        }
        for (int i = 0; i < allocated; i++) {
            Fireball f = slots[i];
            if (f.active) {
                f.beforePick(this, acked, skipped, allowance);
                if (!f.active) {
                    size--;
                }
            }
        }
    }

    /**
     * A tick the client may have run just now without a flying packet to come (a use whose rotation packet was all it
     * sent): {@link SkippedTicks#allowance} for a client that skips idle ticks, +infinity for one that does not.
     */
    public void optionalTick(double allowance) {
        if (size == 0) {
            return;
        }
        for (int i = 0; i < allocated; i++) {
            Fireball f = slots[i];
            if (f.active && !f.lost && f.optional(1, allowance) > 0) {
                for (int b = 0; b < f.branches; b++) {
                    if (f.shown[b]) {
                        f.mayTick(this, b, 1);
                    }
                }
            }
        }
    }

    /** The client's tick after the pick: every fireball moves ({@code EntityFireball.onUpdate}). */
    public void advance() {
        if (size == 0) {
            return;
        }
        for (int i = 0; i < allocated; i++) {
            if (slots[i].active) {
                slots[i].advance(this);
            }
        }
    }

    /** After {@link #advance} for a client that skips idle ticks: {@link SkippedTicks#now} and {@link SkippedTicks#floor}. */
    public void settleClock(double now, double floor) {
        if (size == 0) {
            return;
        }
        for (int i = 0; i < allocated; i++) {
            if (slots[i].active) {
                slots[i].clock = Math.max(Math.min(slots[i].clock, now), floor);
            }
        }
    }

    /** One fireball and the states the client may show it in. */
    public static final class Fireball implements PickTarget {

        private boolean active;
        private int entityId;
        /** The transaction written before the spawn. */
        private long spawnSeq;
        private int type;
        /** No longer judged: too many branches or pending packets, or no speed in the spawn. */
        private boolean lost;
        /** The viewer hit it in the tick being resolved. */
        private boolean hit;
        private double halfWidth;
        private double height;
        /** Up to 1.20.6 the acceleration, from 1.21 on the motion it spawns with. */
        private double accX;
        private double accY;
        private double accZ;
        /** The skip clock of the branches' fastest state ({@link TrackedPlayer}). */
        private double clock;
        /** The client's {@code serverPos} after the last packet written (fixed point). */
        private int serverX;
        private int serverY;
        private int serverZ;

        // Pending packets in write order; index 0 is the oldest not yet applied by every branch.
        private final int[] eventKind = new int[MAX_EVENTS];
        private final int[] eventA = new int[MAX_EVENTS];
        private final int[] eventB = new int[MAX_EVENTS];
        private final int[] eventC = new int[MAX_EVENTS];
        private final long[] eventSeq = new long[MAX_EVENTS];
        private int events;

        // Branches: the box of its positions (one point for a 1.8 client), its motion after the fewest and after the most
        // ticks, packets applied (index into the pending list), shown (spawned, not destroyed).
        private final double[] x = new double[MAX_BRANCHES];
        private final double[] y = new double[MAX_BRANCHES];
        private final double[] z = new double[MAX_BRANCHES];
        private final double[] toX = new double[MAX_BRANCHES];
        private final double[] toY = new double[MAX_BRANCHES];
        private final double[] toZ = new double[MAX_BRANCHES];
        private final double[] mx = new double[MAX_BRANCHES];
        private final double[] my = new double[MAX_BRANCHES];
        private final double[] mz = new double[MAX_BRANCHES];
        private final double[] fastX = new double[MAX_BRANCHES];
        private final double[] fastY = new double[MAX_BRANCHES];
        private final double[] fastZ = new double[MAX_BRANCHES];
        private final int[] applied = new int[MAX_BRANCHES];
        private final boolean[] shown = new boolean[MAX_BRANCHES];
        /** A move or teleport may have lifted it out of a block. */
        private final boolean[] lifted = new boolean[MAX_BRANCHES];
        /** How far off the position may be: a lifted fireball does not ignore the close teleport this one ignored. */
        private final double[] radius = new double[MAX_BRANCHES];
        private int branches;
        /** Indices of the branches the client shows the fireball in, for {@link PickTarget}. */
        private final int[] visible = new int[MAX_BRANCHES];
        private int visibleCount;
        /** Where it may have been before this span's packets, for a hit in one of the span's skipped ticks. */
        private final Aabb before = new Aabb();
        private boolean hasBefore;

        private void start(Fireballs world, int id, int kind, int speedX, int speedY, int speedZ, long seq) {
            active = true;
            hit = false;
            spawnSeq = seq;
            entityId = id;
            type = kind;
            boolean large = kind == LARGE;
            halfWidth = large ? (double) (1.0F / 2.0F) : (double) (0.3125F / 2.0F);
            height = large ? (double) 1.0F : (double) 0.3125F;
            // EntityFireball(world, x, y, z, accelX, accelY, accelZ): MathHelper.sqrt_double is a float.
            double ax = speedX / 8000.0D;
            double ay = speedY / 8000.0D;
            double az = speedZ / 8000.0D;
            double length = (double) (float) Math.sqrt(ax * ax + ay * ay + az * az);
            lost = length == 0.0D && !world.standsWithoutSpeed;
            if (world.flight != Protocols.FIREBALL_ACCELERATED) {
                // AbstractHurtingProjectile/Projectile/Entity.recreateFromPacket: the packet's speed is its motion.
                double scale = world.lowPrecision ? LowPrecisionVelocity.scale(ax, ay, az) : 0.0D;
                accX = world.lowPrecision ? LowPrecisionVelocity.component(ax, scale) : ax;
                accY = world.lowPrecision ? LowPrecisionVelocity.component(ay, scale) : ay;
                accZ = world.lowPrecision ? LowPrecisionVelocity.component(az, scale) : az;
            } else if (length == 0.0D) {
                accX = 0.0D;
                accY = 0.0D;
                accZ = 0.0D;
            } else {
                accX = ax / length * 0.1D;
                accY = ay / length * 0.1D;
                accZ = az / length * 0.1D;
            }
            hasBefore = false;
            events = 0;
            branches = 1;
            applied[0] = 0;
            shown[0] = false;
            visibleCount = 0;
        }

        private void event(int kind, int a, int b, int c, long seq) {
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

        private void beforePick(Fireballs world, long acked, int skipped, double allowance) {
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
                if (optional > 0 && shown[b]) {
                    mayTick(world, b, optional);
                    if (applied[b] < forced) {
                        rememberBefore(b);
                    }
                }
                while (applied[b] < forced) {
                    apply(world, b, applied[b]++, optional);
                }
            }
            // Split: each branch may also have applied any further run of the possible packets.
            for (int b = 0; b < count && !lost; b++) {
                int base = b;
                for (int upTo = applied[b] + 1; upTo <= possible; upTo++) {
                    int n = branches;
                    if (n == MAX_BRANCHES) {
                        lost = true;
                        break;
                    }
                    copy(base, n);
                    while (applied[n] < upTo) {
                        apply(world, n, applied[n]++, optional);
                    }
                    branches++;
                    base = n;
                }
            }
            if (lost) {
                return;
            }
            dedupe();
            compact();
            visibleCount = 0;
            boolean anyLeft = false;
            for (int b = 0; b < branches; b++) {
                if (shown[b]) {
                    visible[visibleCount++] = b;
                }
                if (shown[b] || applied[b] < events) {
                    anyLeft = true;
                }
            }
            if (!anyLeft) {
                // Destroyed in every branch, and nothing more can come for this id.
                active = false;
            }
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

        /** Up to {@code ticks} ticks the client may have run or not: the fastest state takes them, the slowest none. */
        private void mayTick(Fireballs world, int b, int ticks) {
            for (int i = 0; i < ticks; i++) {
                if (world.flight == Protocols.FIREBALL_FASTER_THEN_MOVED) {
                    faster(world, b);
                }
                x[b] += Math.min(0.0D, Math.min(mx[b], fastX[b]));
                y[b] += Math.min(0.0D, Math.min(my[b], fastY[b]));
                z[b] += Math.min(0.0D, Math.min(mz[b], fastZ[b]));
                toX[b] += Math.max(0.0D, Math.max(mx[b], fastX[b]));
                toY[b] += Math.max(0.0D, Math.max(my[b], fastY[b]));
                toZ[b] += Math.max(0.0D, Math.max(mz[b], fastZ[b]));
                if (world.flight != Protocols.FIREBALL_FASTER_THEN_MOVED) {
                    faster(world, b);
                }
            }
        }

        private void rememberBefore(int b) {
            branchBounds(b, bounds).expand(radius[b]);
            if (hasBefore) {
                before.set(Math.min(before.minX, bounds.minX), Math.min(before.minY, bounds.minY),
                        Math.min(before.minZ, bounds.minZ), Math.max(before.maxX, bounds.maxX),
                        Math.max(before.maxY, bounds.maxY), Math.max(before.maxZ, bounds.maxZ));
            } else {
                before.copyFrom(bounds);
                hasBefore = true;
            }
        }

        private final Aabb bounds = new Aabb();

        /** Applies packet {@code e}; up to {@code optional} of the span's ticks may have followed it. */
        private void apply(Fireballs world, int b, int e, int optional) {
            int kind = eventKind[e];
            switch (kind) {
                case SPAWN:
                    shown[b] = true;
                    moveTo(b, eventA[e] / 32.0D, eventB[e] / 32.0D, eventC[e] / 32.0D);
                    if (world.flight == Protocols.FIREBALL_ACCELERATED) {
                        motion(b, 0.0D, 0.0D, 0.0D);
                    } else {
                        motion(b, accX, accY, accZ);
                    }
                    lifted[b] = false;
                    break;
                case TELEPORT:
                    teleport(world, b, eventA[e] / 32.0D, eventB[e] / 32.0D, eventC[e] / 32.0D);
                    lifted[b] = world.lifts;
                    break;
                case MOVE:
                    moveTo(b, eventA[e] / 32.0D, eventB[e] / 32.0D, eventC[e] / 32.0D);
                    lifted[b] = world.lifts;
                    break;
                case VELOCITY: {
                    double vx = eventA[e] / 8000.0D;
                    double vy = eventB[e] / 8000.0D;
                    double vz = eventC[e] / 8000.0D;
                    if (world.lowPrecision) {
                        double scale = LowPrecisionVelocity.scale(vx, vy, vz);
                        motion(b, LowPrecisionVelocity.component(vx, scale), LowPrecisionVelocity.component(vy, scale),
                                LowPrecisionVelocity.component(vz, scale));
                    } else {
                        motion(b, vx, vy, vz);
                    }
                    break;
                }
                default:
                    shown[b] = false;
                    break;
            }
            if (optional > 0 && shown[b]) {
                mayTick(world, b, optional);
            }
        }

        private void moveTo(int b, double px, double py, double pz) {
            x[b] = px;
            y[b] = py;
            z[b] = pz;
            toX[b] = px;
            toY[b] = py;
            toZ[b] = pz;
            radius[b] = 0.0D;
        }

        private void motion(int b, double vx, double vy, double vz) {
            mx[b] = vx;
            my[b] = vy;
            mz[b] = vz;
            fastX[b] = vx;
            fastY[b] = vy;
            fastZ[b] = vz;
        }

        /** {@code handleEntityTeleport}: up to 1.16.1 a position already this close is kept. */
        private void teleport(Fireballs world, int b, double tx, double ty, double tz) {
            if (!world.nearStays || x[b] - tx >= NEAR || tx - toX[b] >= NEAR || y[b] - ty >= NEAR / 2.0D
                    || ty - toY[b] >= NEAR / 2.0D || z[b] - tz >= NEAR || tz - toZ[b] >= NEAR) {
                moveTo(b, tx, ty, tz);
            } else if (x[b] == toX[b] && y[b] == toY[b] && z[b] == toZ[b]) {
                radius[b] = lifted[b] ? 2.0D * NEAR : 0.0D;
            } else {
                // Kept if it was this close, else moved.
                moveTo(b, tx, ty, tz);
                radius[b] = NEAR;
            }
        }

        private void copy(int from, int to) {
            x[to] = x[from];
            y[to] = y[from];
            z[to] = z[from];
            toX[to] = toX[from];
            toY[to] = toY[from];
            toZ[to] = toZ[from];
            mx[to] = mx[from];
            my[to] = my[from];
            mz[to] = mz[from];
            fastX[to] = fastX[from];
            fastY[to] = fastY[from];
            fastZ[to] = fastZ[from];
            applied[to] = applied[from];
            shown[to] = shown[from];
            lifted[to] = lifted[from];
            radius[to] = radius[from];
        }

        private void dedupe() {
            for (int a = 0; a < branches; a++) {
                for (int b = branches - 1; b > a; b--) {
                    if (applied[a] == applied[b] && shown[a] == shown[b] && (!shown[a]
                            || lifted[a] == lifted[b] && radius[a] == radius[b] && same(x, a, b) && same(y, a, b)
                            && same(z, a, b) && same(toX, a, b) && same(toY, a, b) && same(toZ, a, b)
                            && same(mx, a, b) && same(my, a, b) && same(mz, a, b) && same(fastX, a, b)
                            && same(fastY, a, b) && same(fastZ, a, b))) {
                        copy(branches - 1, b);
                        branches--;
                    }
                }
            }
        }

        private boolean same(double[] values, int a, int b) {
            return Math.abs(values[a] - values[b]) < SAME;
        }

        /** Drops the packets every branch has applied. */
        private void compact() {
            int done = events;
            for (int b = 0; b < branches; b++) {
                done = Math.min(done, applied[b]);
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
                applied[b] -= done;
            }
        }

        private void advance(Fireballs world) {
            lost |= hit;
            if (lost) {
                return;
            }
            for (int b = 0; b < branches; b++) {
                if (!shown[b]) {
                    continue;
                }
                if (world.flight == Protocols.FIREBALL_FASTER_THEN_MOVED) {
                    // 1.21.2+: faster first, then along the motion, or stopped somewhere on it.
                    slower(world, b);
                    faster(world, b);
                    x[b] += Math.min(0.0D, Math.min(mx[b], fastX[b]));
                    y[b] += Math.min(0.0D, Math.min(my[b], fastY[b]));
                    z[b] += Math.min(0.0D, Math.min(mz[b], fastZ[b]));
                    toX[b] += Math.max(0.0D, Math.max(mx[b], fastX[b]));
                    toY[b] += Math.max(0.0D, Math.max(my[b], fastY[b]));
                    toZ[b] += Math.max(0.0D, Math.max(mz[b], fastZ[b]));
                    continue;
                }
                // EntityFireball.onUpdate: move, then accelerate and slow down (motion factor 0.95F).
                x[b] += Math.min(mx[b], fastX[b]);
                y[b] += Math.min(my[b], fastY[b]);
                z[b] += Math.min(mz[b], fastZ[b]);
                toX[b] += Math.max(mx[b], fastX[b]);
                toY[b] += Math.max(my[b], fastY[b]);
                toZ[b] += Math.max(mz[b], fastZ[b]);
                slower(world, b);
                faster(world, b);
            }
        }

        /** The motion's own tick in the branch's slowest state. */
        private void slower(Fireballs world, int b) {
            double length = length(world, mx[b], my[b], mz[b]);
            mx[b] = faster(mx[b], accX, length);
            my[b] = faster(my[b], accY, length);
            mz[b] = faster(mz[b], accZ, length);
        }

        /** The same in its fastest state. */
        private void faster(Fireballs world, int b) {
            double length = length(world, fastX[b], fastY[b], fastZ[b]);
            fastX[b] = faster(fastX[b], accX, length);
            fastY[b] = faster(fastY[b], accY, length);
            fastZ[b] = faster(fastZ[b], accZ, length);
        }

        /** {@code v} a tick later: up to 1.20.6 ({@code length} -1) plus {@code a}, 1.21+ plus 0.1 along the motion. */
        private double faster(double v, double a, double length) {
            double gain = length < 0.0D ? a : length == 0.0D ? 0.0D : v / length * 0.1D;
            return (v + gain) * MOTION_FACTOR;
        }

        /** The motion's length as {@code movement.normalize()} divides by it: 0 if it gives zero, -1 up to 1.20.6. */
        private double length(Fireballs world, double vx, double vy, double vz) {
            if (world.flight == Protocols.FIREBALL_ACCELERATED) {
                return -1.0D;
            }
            double length = Math.sqrt(vx * vx + vy * vy + vz * vz);
            return length < (world.flight == Protocols.FIREBALL_FASTER_THEN_MOVED ? SHORTEST : SHORTEST_1_21)
                    ? 0.0D : length;
        }

        public int entityId() {
            return entityId;
        }

        /** The {@code S0E} object type: {@link #LARGE}, {@link #SMALL} or {@link #WITHER_SKULL}. */
        public int type() {
            return type;
        }

        /**
         * Whether the 1.8.9 mouse-over can pick it at all: only a large fireball; {@code EntitySmallFireball} and
         * {@code EntityWitherSkull} return false from {@code canBeCollidedWith}.
         */
        public boolean pickable() {
            return type == LARGE;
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
            return index == visibleCount ? out.copyFrom(before) : branchBounds(visible[index], out);
        }

        private Aabb branchBounds(int b, Aabb out) {
            return out.set(x[b] - halfWidth, y[b], z[b] - halfWidth, toX[b] + halfWidth,
                    toY[b] + height + (lifted[b] ? MAX_LIFT : 0.0D), toZ[b] + halfWidth);
        }

        @Override
        public double branchRadius(int index) {
            return index == visibleCount ? 0.0D : radius[visible[index]];
        }

        @Override
        public boolean lowResolution() {
            return false;
        }

        /** Branch {@code index}'s centre (for tests and alerts). */
        public double branchX(int index) {
            return x[visible[index]];
        }

        public double branchY(int index) {
            return y[visible[index]];
        }

        public double branchZ(int index) {
            return z[visible[index]];
        }
    }
}
