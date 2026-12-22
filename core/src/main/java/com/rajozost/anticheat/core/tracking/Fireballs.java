package com.rajozost.anticheat.core.tracking;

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
 * acceleration on the client; it is not judged.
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

    private final Fireball[] slots = new Fireball[MAX_FIREBALLS];
    /** Slots in use from the front (allocated), and fireballs tracked now. */
    private int allocated;
    private int size;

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
        Fireball f = get(entityId);
        if (f == null) {
            f = free();
            if (f == null) {
                return;
            }
            size++;
        }
        f.start(entityId, type, speedX, speedY, speedZ, seq);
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
        if (size == 0) {
            return;
        }
        for (int i = 0; i < allocated; i++) {
            Fireball f = slots[i];
            if (f.active) {
                f.beforePick(acked);
                if (!f.active) {
                    size--;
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
                slots[i].advance();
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
        private double accX;
        private double accY;
        private double accZ;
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

        // Branches: position, motion, packets applied (index into the pending list), shown (spawned, not destroyed).
        private final double[] x = new double[MAX_BRANCHES];
        private final double[] y = new double[MAX_BRANCHES];
        private final double[] z = new double[MAX_BRANCHES];
        private final double[] mx = new double[MAX_BRANCHES];
        private final double[] my = new double[MAX_BRANCHES];
        private final double[] mz = new double[MAX_BRANCHES];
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

        private void start(int id, int kind, int speedX, int speedY, int speedZ, long seq) {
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
            lost = length == 0.0D;
            accX = ax / length * 0.1D;
            accY = ay / length * 0.1D;
            accZ = az / length * 0.1D;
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

        private void beforePick(long acked) {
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
            int count = branches;
            for (int b = 0; b < count; b++) {
                while (applied[b] < forced) {
                    apply(b, applied[b]++);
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
                        apply(n, applied[n]++);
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

        private void apply(int b, int e) {
            int kind = eventKind[e];
            switch (kind) {
                case SPAWN:
                    shown[b] = true;
                    x[b] = eventA[e] / 32.0D;
                    y[b] = eventB[e] / 32.0D;
                    z[b] = eventC[e] / 32.0D;
                    mx[b] = 0.0D;
                    my[b] = 0.0D;
                    mz[b] = 0.0D;
                    lifted[b] = false;
                    radius[b] = 0.0D;
                    break;
                case TELEPORT: {
                    double tx = eventA[e] / 32.0D;
                    double ty = eventB[e] / 32.0D;
                    double tz = eventC[e] / 32.0D;
                    // NetHandlerPlayClient.handleEntityTeleport keeps a position already this close.
                    if (Math.abs(x[b] - tx) < NEAR && Math.abs(y[b] - ty) < NEAR / 2.0D
                            && Math.abs(z[b] - tz) < NEAR) {
                        radius[b] = lifted[b] ? 2.0D * NEAR : 0.0D;
                    } else {
                        x[b] = tx;
                        y[b] = ty;
                        z[b] = tz;
                        radius[b] = 0.0D;
                    }
                    lifted[b] = true;
                    break;
                }
                case MOVE:
                    x[b] = eventA[e] / 32.0D;
                    y[b] = eventB[e] / 32.0D;
                    z[b] = eventC[e] / 32.0D;
                    lifted[b] = true;
                    radius[b] = 0.0D;
                    break;
                case VELOCITY:
                    mx[b] = eventA[e] / 8000.0D;
                    my[b] = eventB[e] / 8000.0D;
                    mz[b] = eventC[e] / 8000.0D;
                    break;
                default:
                    shown[b] = false;
                    break;
            }
        }

        private void copy(int from, int to) {
            x[to] = x[from];
            y[to] = y[from];
            z[to] = z[from];
            mx[to] = mx[from];
            my[to] = my[from];
            mz[to] = mz[from];
            applied[to] = applied[from];
            shown[to] = shown[from];
            lifted[to] = lifted[from];
            radius[to] = radius[from];
        }

        private void dedupe() {
            for (int a = 0; a < branches; a++) {
                for (int b = branches - 1; b > a; b--) {
                    if (applied[a] == applied[b] && shown[a] == shown[b] && (!shown[a]
                            || lifted[a] == lifted[b] && radius[a] == radius[b] && Math.abs(x[a] - x[b]) < SAME && Math.abs(y[a] - y[b]) < SAME
                            && Math.abs(z[a] - z[b]) < SAME && Math.abs(mx[a] - mx[b]) < SAME
                            && Math.abs(my[a] - my[b]) < SAME && Math.abs(mz[a] - mz[b]) < SAME)) {
                        copy(branches - 1, b);
                        branches--;
                    }
                }
            }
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

        private void advance() {
            lost |= hit;
            if (lost) {
                return;
            }
            for (int b = 0; b < branches; b++) {
                if (!shown[b]) {
                    continue;
                }
                // EntityFireball.onUpdate: move, then accelerate and slow down (motion factor 0.95F).
                x[b] += mx[b];
                y[b] += my[b];
                z[b] += mz[b];
                mx[b] = (mx[b] + accX) * MOTION_FACTOR;
                my[b] = (my[b] + accY) * MOTION_FACTOR;
                mz[b] = (mz[b] + accZ) * MOTION_FACTOR;
            }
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
            return !lost && visibleCount > 0;
        }

        @Override
        public int branchCount() {
            return visibleCount;
        }

        @Override
        public Aabb branchBox(int index, Aabb out) {
            int b = visible[index];
            return out.set(x[b] - halfWidth, y[b], z[b] - halfWidth, x[b] + halfWidth,
                    y[b] + height + (lifted[b] ? MAX_LIFT : 0.0D), z[b] + halfWidth);
        }

        @Override
        public double branchRadius(int index) {
            return radius[visible[index]];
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
