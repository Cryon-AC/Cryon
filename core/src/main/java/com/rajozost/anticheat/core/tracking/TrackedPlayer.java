package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.geometry.Aabb;

import java.util.Arrays;

/**
 * One other player as seen by one viewer's client, reconstructed from the outbound packets that viewer received.
 *
 * <h2>Client model (1.8.9, verified against decompiled sources; see docs/reference/client-1.8.9.md)</h2>
 * <ul>
 *   <li>Received entity packets only set an interpolation target ({@code EntityOtherPlayerMP.setPositionAndRotation2},
 *       3 increments). The entity moves 1/increments of the remaining distance in each client tick's
 *       {@code onLivingUpdate}. Look-only packets also restart interpolation towards the unchanged server position.</li>
 *   <li>Teleports whose target is within 1/32 (x, z) and 1/64 (y) of the current position keep the current position
 *       as the target.</li>
 *   <li>Spawn sets the position directly, with no interpolation.</li>
 *   <li>Packets are processed in frame batches before the frame's ticks. Mouse-over runs at the start of a tick, so an
 *       attack in client tick k sees the entity as it was after the entity update of tick k-1.</li>
 * </ul>
 *
 * <h2>Uncertainty</h2>
 * Each queued update carries the sequence number of the last own transaction written before it. At the end of a
 * client tick with acknowledged sequence {@code A}: updates with {@code seqBefore < A} have certainly been processed
 * before that tick, updates with {@code seqBefore > A} certainly have not, and updates with {@code seqBefore == A}
 * may or may not have been. Each possibility is kept as a separate branch.
 *
 * <p>Branches that applied the same updates and share target and interpolation step only differ by when updates were
 * applied, and the difference shrinks with every interpolation step. Such branches are merged when closer than
 * {@link #MERGE_DISTANCE}, or when the branch limit is reached; a merged branch carries a radius that bounds every
 * position it stands for, so merging never loses a legitimate interpretation. The radius shrinks with the
 * interpolation like the positions do ({@code e' = e * (1 - 1/increments)}).
 */
public final class TrackedPlayer {

    public static final int MAX_BRANCHES = 32;
    /** Branches closer than this are merged (the radius absorbs the difference). */
    public static final double MERGE_DISTANCE = 1.0e-3D;
    private static final int QUEUE_CAPACITY = 256;
    /**
     * Arrays start this small and double up to {@link #QUEUE_CAPACITY} / {@link #MAX_BRANCHES} only when a busy or
     * lagging entity needs it: a viewer keeps one of these per visible player, mostly with 1-3 branches and a few
     * queued updates (about 1 KB instead of 10 KB).
     */
    private static final int INITIAL_QUEUE = 16;
    private static final int INITIAL_BRANCHES = 4;

    /** Doubles per branch in {@link #state}: x, y, z, target x, y, z, radius. */
    static final int STRIDE = 7;
    private static final int X = 0;
    private static final int Y = 1;
    private static final int Z = 2;
    private static final int TX = 3;
    private static final int TY = 4;
    private static final int TZ = 5;
    private static final int R = 6;
    /** {@code 1 - 1/inc}: the radius factor of an interpolation step with {@code inc} steps left. */
    private static final double KEEP_2 = 1.0D - 1.0D / 2.0D;
    private static final double KEEP_3 = 1.0D - 1.0D / 3.0D;

    private static final byte KIND_MOVE = 0;
    private static final byte KIND_TELEPORT = 1;

    private final int entityId;
    /** {@code S0F} type of a tracked mob, or -1 for a player. */
    private final int mobType;
    /** Box half width and height as the client's {@code Entity.setPosition} builds it. */
    private final double halfWidth;
    private final double standingHeight;
    /** The height now: {@link #CROUCHING_HEIGHT} while the client certainly shows the crouching pose, else standing. */
    private double height;
    /** A 1.14+ player's box in the crouching pose ({@code Player.POSES}: 0.6 by 1.5F). */
    public static final double CROUCHING_HEIGHT = (double) 1.5F;
    /** Flag byte last sent ({@link #onFlags}), the transaction before its last sneak change, and if that is acked. */
    private int flags;
    private long flagsSeq;
    private boolean flagsAcked = true;
    private boolean poses;

    // Server-side fixed-point position in outbound order (the client's serverPosX/Y/Z after processing everything).
    private int serverX;
    private int serverY;
    private int serverZ;

    // Update queue, indexed by absolute update number modulo its (power of two) length.
    private byte[] kinds = new byte[INITIAL_QUEUE];
    private int[] targetX = new int[INITIAL_QUEUE];
    private int[] targetY = new int[INITIAL_QUEUE];
    private int[] targetZ = new int[INITIAL_QUEUE];
    private long[] seqBefore = new long[INITIAL_QUEUE];
    private int queueMask = INITIAL_QUEUE - 1;
    private long queueHead; // lowest retained absolute index
    private long queueTail; // next absolute index

    /**
     * Branches: candidate client-side states at the end of the last simulated tick, {@link #STRIDE} doubles each in
     * one array (position, target, radius) plus one long each (updates applied and interpolation steps left).
     */
    private int branchCount;
    private double[] state = new double[INITIAL_BRANCHES * STRIDE];
    private long[] key = new long[INITIAL_BRANCHES];
    /**
     * Where the next generation is built when ticked alone ({@link #tick(long, boolean)}); an {@link EntityTracker}
     * builds every entity's in one shared {@link Generation} instead, so this stays null there.
     */
    private Generation ownScratch;

    private boolean degraded;
    /**
     * While degraded: a box holding every position the client can show, so the reconstruction can resume. The client
     * only ever moves towards a target (a convex step), so it stays within the box of the branches (with their radius)
     * and every target queued when tracking was lost, grown by every target queued since.
     */
    private boolean hullActive;
    private double hullMinX;
    private double hullMinY;
    private double hullMinZ;
    private double hullMaxX;
    private double hullMaxY;
    private double hullMaxZ;
    /** Ticks in a row, while degraded, with one branch that applied every update. */
    private int cleanTicks;
    /**
     * The hull holds positions the client can reach off its update path ({@link #seatWithin}: a dismount puts the rider
     * on its vehicle), so the resync keeps the hull's diagonal as radius even at rest.
     */
    private boolean offPath;
    /**
     * Clean ticks after which the lost history no longer matters except as a distance: any update applied before them
     * has finished its 3 interpolation steps, and each one applied in them was applied at a known tick, so the client
     * and the branch share target and step and their distance shrinks like a merged branch's radius.
     */
    private static final int RESYNC_TICKS = 3;
    private double maxRadius;
    private final long spawnSeq;

    /** Transaction sequence before the destroy packet, or -1 while alive in the client's world. */
    private long destroySeq = -1;

    /**
     * Creates the entity from a spawn packet. {@code spawnSeqBefore} is the last own transaction written before the
     * spawn; until the client has processed it, the entity is not in the client's world.
     */
    public TrackedPlayer(int entityId, int fixedX, int fixedY, int fixedZ, long spawnSeqBefore) {
        this(entityId, -1, fixedX, fixedY, fixedZ, spawnSeqBefore);
    }

    /** A mob of {@link MobSizes} type {@code mobType} (-1: a player), from its spawn packet. */
    public TrackedPlayer(int entityId, int mobType, int fixedX, int fixedY, int fixedZ, long spawnSeqBefore) {
        this.entityId = entityId;
        this.mobType = mobType;
        this.halfWidth = mobType < 0 ? Aabb.PLAYER_HALF_WIDTH : MobSizes.halfWidth(mobType);
        this.standingHeight = mobType < 0 ? Aabb.PLAYER_HEIGHT : MobSizes.height(mobType);
        this.height = standingHeight;
        this.serverX = fixedX;
        this.serverY = fixedY;
        this.serverZ = fixedZ;
        double x = fixedX / 32.0D;
        double y = fixedY / 32.0D;
        double z = fixedZ / 32.0D;
        branchCount = 1;
        state[X] = x;
        state[Y] = y;
        state[Z] = z;
        state[TX] = x;
        state[TY] = y;
        state[TZ] = z;
        state[R] = 0.0D;
        key[0] = 0L;
        this.spawnSeq = spawnSeqBefore;
    }

    public int entityId() {
        return entityId;
    }

    /**
     * The flag byte from a spawn or {@code S1C}, written after transaction {@code seqBefore}. A change of the sneak bit
     * shows the standing box until the client has certainly processed it (the larger box: the crouching one is inside
     * it), then the box of the flag ({@link #setPoses}).
     */
    public void onFlags(int flags, long seqBefore) {
        if (((flags ^ this.flags) & SNEAKING) != 0) {
            flagsSeq = seqBefore;
            flagsAcked = false;
            height = standingHeight;
        }
        this.flags = flags;
    }

    /** The flag byte last sent ({@link #onFlags}), 0 before any. */
    public int flags() {
        return flags;
    }

    /** Whether the viewer gives a sneaking player the crouching pose (1.14+); never for a mob. */
    public void setPoses(boolean on) {
        poses = on && mobType < 0;
        height = pose();
    }

    private double pose() {
        return poses && flagsAcked && (flags & SNEAKING) != 0 ? CROUCHING_HEIGHT : standingHeight;
    }

    private static final int SNEAKING = 2;

    /** {@code S0F} type if this is a mob, -1 for a player. */
    public int mobType() {
        return mobType;
    }

    /** True once the client has certainly processed the spawn packet. */
    public boolean spawnedOnClient(long ackedSeq) {
        return ackedSeq > spawnSeq;
    }

    public void onRelativeMove(int dx, int dy, int dz, long seq) {
        serverX += dx;
        serverY += dy;
        serverZ += dz;
        enqueue(KIND_MOVE, seq);
    }

    public void onTeleport(int fixedX, int fixedY, int fixedZ, long seq) {
        serverX = fixedX;
        serverY = fixedY;
        serverZ = fixedZ;
        enqueue(KIND_TELEPORT, seq);
    }

    public void onDestroy(long seq) {
        destroySeq = seq;
    }

    /** True once the client has certainly processed the destroy packet, so the entity can be forgotten. */
    public boolean removableAt(long ackedSeq) {
        return destroySeq >= 0 && ackedSeq > destroySeq;
    }

    /** True once a destroy packet was written; the client may already have removed the entity. */
    public boolean destroyWritten() {
        return destroySeq >= 0;
    }

    private void enqueue(byte kind, long seq) {
        if (queueTail - queueHead == kinds.length && kinds.length < QUEUE_CAPACITY) {
            growQueue();
        }
        if (queueTail - queueHead == QUEUE_CAPACITY) {
            // The client is far behind; we can no longer reconstruct its view exactly.
            markDegraded();
            queueHead++;
            for (int b = 0; b < branchCount; b++) {
                if (key[b] >> 2 < queueHead) {
                    key[b] = queueHead << 2 | (key[b] & 3L);
                }
            }
        }
        if (hullActive) {
            include(serverX / 32.0D, serverY / 32.0D, serverZ / 32.0D, 0.0D);
        }
        int slot = (int) queueTail & queueMask;
        kinds[slot] = kind;
        targetX[slot] = serverX;
        targetY[slot] = serverY;
        targetZ[slot] = serverZ;
        seqBefore[slot] = seq;
        queueTail++;
    }

    /**
     * Simulates one client tick of this entity, given the acknowledged transaction sequence at the end of that tick.
     */
    public void tick(long ackedSeq) {
        tick(ackedSeq, false);
    }

    /**
     * As {@link #tick(long)}; {@code coarse} (the entity is far from the viewer) merges every candidate into a
     * compatible one (same update count, steps left and target) however far apart they are, widening its radius to
     * cover both. Still a complete reconstruction, only less exact; candidates of one kind share target and step, so
     * the radius shrinks by a third each tick back near and the view is exact long before the entity is in reach.
     */
    public void tick(long ackedSeq, boolean coarse) {
        if (ownScratch == null) {
            ownScratch = new Generation();
        }
        tick(ackedSeq, coarse, ownScratch);
    }

    /** As {@link #tick(long, boolean)}, building the next generation in {@code next} (not used by anyone else now). */
    void tick(long ackedSeq, boolean coarse, Generation next) {
        tick(ackedSeq, coarse, next, false);
    }

    /**
     * As {@link #tick(long, boolean, Generation)}; {@code optional}: the client may or may not have ended a tick here,
     * so every branch is kept both as it is and as its successor.
     */
    void tick(long ackedSeq, boolean coarse, Generation next, boolean optional) {
        if (!flagsAcked && flagsSeq < ackedSeq) {
            flagsAcked = true;
            height = pose();
        }
        // Updates are queued in wire order, so seqBefore is non-decreasing along the queue.
        long must = queueHead;
        while (must < queueTail && seqBefore[(int) must & queueMask] < ackedSeq) {
            must++;
        }
        long may = must;
        while (may < queueTail && seqBefore[(int) may & queueMask] <= ackedSeq) {
            may++;
        }

        next.count = 0;
        next.groups = 0;
        if (optional) {
            for (int b = 0; b < branchCount; b++) {
                int o = b * STRIDE;
                insert(next, coarse, state[o + X], state[o + Y], state[o + Z], state[o + TX], state[o + TY],
                        state[o + TZ], state[o + R], key[b]);
            }
        }
        for (int b = 0; b < branchCount; b++) {
            long applied = key[b] >> 2;
            long lo = Math.max(applied, must);
            long hi = Math.max(applied, may);
            for (long count = lo; count <= hi; count++) {
                emit(next, coarse, b, count);
            }
        }

        // The next generation becomes the current one.
        int n = next.count;
        if (n > key.length) {
            growBranches(n);
        }
        System.arraycopy(next.state, 0, state, 0, n * STRIDE);
        System.arraycopy(next.key, 0, key, 0, n);
        branchCount = n;
        maxRadius = 0.0D;
        long minApplied = Long.MAX_VALUE;
        for (int b = 0; b < n; b++) {
            maxRadius = Math.max(maxRadius, state[b * STRIDE + R]);
            minApplied = Math.min(minApplied, key[b] >> 2);
        }

        // Drop updates every branch has applied.
        if (minApplied != Long.MAX_VALUE && minApplied > queueHead) {
            queueHead = minApplied;
        }
        if (optional) {
            // Not certainly a tick: not counted among the clean ticks the resync waits for.
            return;
        }
        if (degraded && hullActive && branchCount == 1 && key[0] >> 2 == queueTail) {
            if (++cleanTicks >= RESYNC_TICKS) {
                // The client is somewhere in the box; from here on the distance shrinks with the interpolation.
                double dx = hullMaxX - hullMinX;
                double dy = hullMaxY - hullMinY;
                double dz = hullMaxZ - hullMinZ;
                // (At rest both have reached the shared target: nothing to add, unless the client was put off the
                // path of the updates.)
                if ((key[0] & 3L) > 0 || offPath) {
                    state[R] = Math.max(state[R], Math.sqrt(dx * dx + dy * dy + dz * dz));
                }
                maxRadius = state[R];
                degraded = false;
                hullActive = false;
                offPath = false;
                cleanTicks = 0;
            }
        } else {
            cleanTicks = 0;
        }
    }

    /**
     * Tracking is lost: from now on the box of every position the client can show is kept (see {@link #hullActive}).
     * Uses the current generation of branches, which is complete when this is called (before its successors replace
     * it, or from {@link #enqueue} between ticks).
     */
    private void markDegraded() {
        degraded = true;
        cleanTicks = 0;
        if (hullActive) {
            return;
        }
        hullActive = true;
        hullMinX = hullMinY = hullMinZ = Double.POSITIVE_INFINITY;
        hullMaxX = hullMaxY = hullMaxZ = Double.NEGATIVE_INFINITY;
        for (int b = 0; b < branchCount; b++) {
            int o = b * STRIDE;
            include(state[o + X], state[o + Y], state[o + Z], state[o + R]);
            include(state[o + TX], state[o + TY], state[o + TZ], 0.0D);
        }
        for (long u = queueHead; u < queueTail; u++) {
            int slot = (int) u & queueMask;
            include(targetX[slot] / 32.0D, targetY[slot] / 32.0D, targetZ[slot] / 32.0D, 0.0D);
        }
    }

    private void include(double x, double y, double z, double r) {
        hullMinX = Math.min(hullMinX, x - r);
        hullMinY = Math.min(hullMinY, y - r);
        hullMinZ = Math.min(hullMinZ, z - r);
        hullMaxX = Math.max(hullMaxX, x + r);
        hullMaxY = Math.max(hullMaxY, y + r);
        hullMaxZ = Math.max(hullMaxZ, z + r);
    }

    /**
     * Builds the successor of branch {@code b} with updates applied up to {@code count} into {@code next}, merging
     * where possible.
     */
    private void emit(Generation next, boolean coarse, int b, long count) {
        int o = b * STRIDE;
        double px = state[o + X];
        double py = state[o + Y];
        double pz = state[o + Z];
        double tx = state[o + TX];
        double ty = state[o + TY];
        double tz = state[o + TZ];
        double r = state[o + R];
        int inc = (int) (key[b] & 3L);
        for (long u = key[b] >> 2; u < count; u++) {
            int slot = (int) u & queueMask;
            double ux = targetX[slot] / 32.0D;
            double uy = targetY[slot] / 32.0D;
            double uz = targetZ[slot] / 32.0D;
            boolean nearTeleport = false;
            if (kinds[slot] == KIND_TELEPORT) {
                double ax = Math.abs(px - ux);
                double ay = Math.abs(py - uy);
                double az = Math.abs(pz - uz);
                nearTeleport = ax < 0.03125D && ay < 0.015625D && az < 0.03125D;
                if (r > 0.0D) {
                    boolean surelyNear = ax < 0.03125D - r && ay < 0.015625D - r && az < 0.03125D - r;
                    boolean surelyFar = ax >= 0.03125D + r || ay >= 0.015625D + r || az >= 0.03125D + r;
                    if (!surelyNear && !surelyFar) {
                        // The merged positions would take different sides of the client's test.
                        markDegraded();
                    }
                }
            }
            if (nearTeleport) {
                tx = px;
                ty = py;
                tz = pz;
            } else {
                tx = ux;
                ty = uy;
                tz = uz;
            }
            inc = 3;
        }
        // One interpolation step: p + (t - p) / inc and r * (1 - 1 / inc). Dividing by 1 or 2 is exact and so is
        // multiplying by 1/2, so those take the cheap form with the same result; only a third needs the division.
        if (inc == 3) {
            px = px + (tx - px) / 3.0D;
            py = py + (ty - py) / 3.0D;
            pz = pz + (tz - pz) / 3.0D;
            r = r * KEEP_3;
            inc = 2;
        } else if (inc == 2) {
            px = px + (tx - px) * 0.5D;
            py = py + (ty - py) * 0.5D;
            pz = pz + (tz - pz) * 0.5D;
            r = r * KEEP_2;
            inc = 1;
        } else if (inc == 1) {
            px = px + (tx - px);
            py = py + (ty - py);
            pz = pz + (tz - pz);
            r = r * 0.0D;
            inc = 0;
        }
        insert(next, coarse, px, py, pz, tx, ty, tz, r, count << 2 | inc);
    }

    /** Adds a successor with key {@code k} to {@code next}, merging it into a compatible one where possible. */
    private void insert(Generation next, boolean coarse, double px, double py, double pz, double tx, double ty,
                        double tz, double r, long k) {
        // Only successors with the same update count, steps left and target can merge: they are chained per such
        // group in the order they were made, so the scan visits exactly the compatible ones, in index order.
        double[] ns = next.state;
        int group = -1;
        for (int g = 0; g < next.groups; g++) {
            if (next.groupKey[g] == k && next.groupTx[g] == tx && next.groupTy[g] == ty && next.groupTz[g] == tz) {
                group = g;
                break;
            }
        }
        int nearest = -1;
        double nearestDistance = Double.POSITIVE_INFINITY;
        if (group >= 0) {
            int[] link = next.link;
            double nearestSquared = Double.POSITIVE_INFINITY;
            for (int m = next.head[group]; m >= 0; m = link[m]) {
                int no = m * STRIDE;
                double dx = ns[no + X] - px;
                double dy = ns[no + Y] - py;
                double dz = ns[no + Z] - pz;
                double squared = dx * dx + dy * dy + dz * dz;
                // sqrt is monotonic: a candidate no closer in squares cannot be strictly nearer, so the root (the
                // costly part of this scan) is only taken when the square improves; the winner is the same as with
                // a root each.
                if (squared < nearestSquared) {
                    nearestSquared = squared;
                    double d = Math.sqrt(squared);
                    if (d < nearestDistance) {
                        nearestDistance = d;
                        nearest = m;
                    }
                }
            }
        }
        int count0 = next.count;
        if (nearest >= 0 && (coarse || nearestDistance <= MERGE_DISTANCE || count0 == MAX_BRANCHES)) {
            int ro = nearest * STRIDE + R;
            ns[ro] = Math.max(ns[ro], nearestDistance + r);
            return;
        }
        if (count0 == MAX_BRANCHES) {
            // Nothing compatible to merge into: the reconstruction is no longer complete.
            markDegraded();
            return;
        }
        int no = count0 * STRIDE;
        ns[no + X] = px;
        ns[no + Y] = py;
        ns[no + Z] = pz;
        ns[no + TX] = tx;
        ns[no + TY] = ty;
        ns[no + TZ] = tz;
        ns[no + R] = r;
        next.key[count0] = k;
        if (group < 0) {
            group = next.groups++;
            next.groupKey[group] = k;
            next.groupTx[group] = tx;
            next.groupTy[group] = ty;
            next.groupTz[group] = tz;
            next.head[group] = count0;
        } else {
            next.link[next.tail[group]] = count0;
        }
        next.tail[group] = count0;
        next.link[count0] = -1;
        next.count = count0 + 1;
    }

    /** Doubles the queue; every retained update moves to its slot under the new mask. */
    private void growQueue() {
        int capacity = kinds.length * 2;
        int mask = capacity - 1;
        byte[] k = new byte[capacity];
        int[] x = new int[capacity];
        int[] y = new int[capacity];
        int[] z = new int[capacity];
        long[] q = new long[capacity];
        for (long u = queueHead; u < queueTail; u++) {
            int from = (int) u & queueMask;
            int to = (int) u & mask;
            k[to] = kinds[from];
            x[to] = targetX[from];
            y[to] = targetY[from];
            z[to] = targetZ[from];
            q[to] = seqBefore[from];
        }
        kinds = k;
        targetX = x;
        targetY = y;
        targetZ = z;
        seqBefore = q;
        queueMask = mask;
    }

    /** Grows the branch arrays to hold {@code needed} branches: doubling, never beyond {@link #MAX_BRANCHES}. */
    private void growBranches(int needed) {
        int capacity = key.length;
        while (capacity < needed) {
            capacity = Math.min(MAX_BRANCHES, capacity * 2);
        }
        state = Arrays.copyOf(state, capacity * STRIDE);
        key = Arrays.copyOf(key, capacity);
    }

    /**
     * A generation of branches being built by {@link #tick(long, boolean, Generation)}, with the successors chained per
     * merge group (same update count, steps left and target). Holds {@link #MAX_BRANCHES} branches; a viewer's trackers
     * ({@link EntityTracker}) share one for all their entities, since only one is ticked at a time.
     */
    public static final class Generation {
        final double[] state = new double[MAX_BRANCHES * STRIDE];
        final long[] key = new long[MAX_BRANCHES];
        /** Per merge group: its update count and steps left ({@link #key}), its target, first and last member. */
        final long[] groupKey = new long[MAX_BRANCHES];
        final double[] groupTx = new double[MAX_BRANCHES];
        final double[] groupTy = new double[MAX_BRANCHES];
        final double[] groupTz = new double[MAX_BRANCHES];
        final int[] head = new int[MAX_BRANCHES];
        final int[] tail = new int[MAX_BRANCHES];
        /** Per successor: the next one of its merge group (made later), or -1. */
        final int[] link = new int[MAX_BRANCHES];
        int count;
        int groups;
    }

    /**
     * Writes where this entity could be on a client that had processed every update written before own transaction
     * {@code freshSeq} (but none after it): a client whose downlink is not held. Points are x, y, z, radius in
     * {@code out} from {@code offset}; returns how many points were written, or 0 when that client would see nothing
     * the current branches do not (no update before {@code freshSeq} is still queued).
     *
     * <p>The entity interpolates towards each new target over 3 ticks, so a fresh client may show it anywhere between
     * the targets written in its last ~200 ms. Updates with {@code seqBefore >= oldSeq} are those; the last one before
     * them is the start of the path. With {@code withBranches} (the fresh client may still be interpolating from
     * where this client shows it now), the current branches are points too. Consecutive points are joined by
     * two samples whose radius spans the segment, so a box between them is covered.
     *
     * <p>Never more than {@code max} points, and never fewer than the view needs: when the exact points do not fit,
     * the branches become one ball around them, then each segment one sample at its middle (radius half its length),
     * and at last everything one ball. Coarser only ever means more positions, so a hit is never refused for it, and
     * a view that is too large is still judged (until 2026-12-20 it was not judged at all, review). O(queue), no
     * allocation.
     */
    public int freshView(long freshSeq, long oldSeq, boolean withBranches, double[] out, int offset, int max) {
        long end = queueHead;
        while (end < queueTail && seqBefore[(int) end & queueMask] < freshSeq) {
            end++;
        }
        long minApplied = Long.MAX_VALUE;
        for (int b = 0; b < branchCount; b++) {
            minApplied = Math.min(minApplied, key[b] >> 2);
        }
        if (end <= minApplied || end == queueHead) {
            return 0;
        }
        long start = end - 1;
        while (start > queueHead && seqBefore[(int) (start - 1) & queueMask] >= oldSeq) {
            start--;
        }
        if (start > queueHead) {
            start--; // where the path towards the first recent target began
        }
        boolean branches = withBranches && branchCount > 0;
        // The branches' centre and how far any of them (with its radius) lies from it.
        double cx = 0.0D;
        double cy = 0.0D;
        double cz = 0.0D;
        double spread = 0.0D;
        if (branches) {
            for (int b = 0; b < branchCount; b++) {
                int so = b * STRIDE;
                cx += state[so + X];
                cy += state[so + Y];
                cz += state[so + Z];
            }
            cx /= branchCount;
            cy /= branchCount;
            cz /= branchCount;
            for (int b = 0; b < branchCount; b++) {
                int so = b * STRIDE;
                double dx = state[so + X] - cx;
                double dy = state[so + Y] - cy;
                double dz = state[so + Z] - cz;
                spread = Math.max(spread, Math.sqrt(dx * dx + dy * dy + dz * dz) + state[so + R]);
            }
        }
        // Points each level of detail needs: updates (endpoints), and per move from a known start its samples.
        int updates = (int) (end - start);
        int moves = 0;
        for (long i = start; i < end; i++) {
            if (kinds[(int) i & queueMask] == KIND_MOVE && (branches || i > start)) {
                moves++;
            }
        }
        boolean ballBranches = branches && branchCount + updates + 2 * moves > max;
        int branchPoints = branches ? (ballBranches ? 1 : branchCount) : 0;
        int samples = branchPoints + updates + 2 * moves <= max ? 2 : 1;
        if (branchPoints + updates + samples * moves > max) {
            return hull(start, end, branches, cx, cy, cz, spread, out, offset);
        }
        int n = 0;
        if (branches) {
            if (ballBranches) {
                int o = offset + 4 * n++;
                out[o] = cx;
                out[o + 1] = cy;
                out[o + 2] = cz;
                out[o + 3] = spread;
            } else {
                for (int b = 0; b < branchCount; b++) {
                    int o = offset + 4 * n++;
                    int so = b * STRIDE;
                    out[o] = state[so + X];
                    out[o + 1] = state[so + Y];
                    out[o + 2] = state[so + Z];
                    out[o + 3] = state[so + R];
                }
            }
        }
        // The path towards the first target starts at whichever branch the fresh client shows: sampled from the
        // branches' centre, each sample grown by how far a branch can be from it.
        double lx = branches ? cx : Double.NaN;
        double ly = cy;
        double lz = cz;
        for (long i = start; i < end; i++) {
            int slot = (int) i & queueMask;
            double x = targetX[slot] / 32.0D;
            double y = targetY[slot] / 32.0D;
            double z = targetZ[slot] / 32.0D;
            if (lx == lx && kinds[slot] == KIND_MOVE) {
                double length = Math.sqrt((x - lx) * (x - lx) + (y - ly) * (y - ly) + (z - lz) * (z - lz));
                for (int k = 1; k <= samples; k++) {
                    // Two samples: at a quarter and three quarters, each covering a quarter of the segment either way.
                    // One: the middle, covering half of it either way. Together every point from one end to the other.
                    double t = samples == 2 ? (2 * k - 1) / 4.0D : 0.5D;
                    int o = offset + 4 * n++;
                    out[o] = lx + (x - lx) * t;
                    out[o + 1] = ly + (y - ly) * t;
                    out[o + 2] = lz + (z - lz) * t;
                    out[o + 3] = length / (2.0D * samples) + spread;
                }
            }
            int o = offset + 4 * n++;
            out[o] = x;
            out[o + 1] = y;
            out[o + 2] = z;
            out[o + 3] = 0.0D;
            lx = x;
            ly = y;
            lz = z;
            spread = 0.0D;
        }
        return n;
    }

    /** {@link #freshView}'s last resort: one ball around the branches and every target of the path. */
    private int hull(long start, long end, boolean branches, double cx, double cy, double cz, double spread,
                     double[] out, int offset) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        if (branches) {
            minX = cx - spread;
            minY = cy - spread;
            minZ = cz - spread;
            maxX = cx + spread;
            maxY = cy + spread;
            maxZ = cz + spread;
        }
        for (long i = start; i < end; i++) {
            int slot = (int) i & queueMask;
            double x = targetX[slot] / 32.0D;
            double y = targetY[slot] / 32.0D;
            double z = targetZ[slot] / 32.0D;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }
        double dx = maxX - minX;
        double dy = maxY - minY;
        double dz = maxZ - minZ;
        out[offset] = (minX + maxX) / 2.0D;
        out[offset + 1] = (minY + maxY) / 2.0D;
        out[offset + 2] = (minZ + maxZ) / 2.0D;
        out[offset + 3] = Math.sqrt(dx * dx + dy * dy + dz * dz) / 2.0D;
        return 1;
    }

    /** Half width of the box ({@code Entity.setPosition}): 0.3 for a player, the mob's own otherwise. */
    public double halfWidth() {
        return halfWidth;
    }

    /** Height of the box. */
    public double height() {
        return height;
    }

    /** Number of candidate client-side states for the current tick. */
    public int branchCount() {
        return branchCount;
    }

    /**
     * The box of every position (not hitbox) the client can show now, in {@code out} (min x, y, z, max x, y, z): each
     * branch grown by its radius, or the hull while {@link #degraded}. With {@code queued} also every queued target, which
     * the client only moves towards (each interpolation step is convex), so the box holds every position until those
     * updates are applied. No allocation.
     */
    public void positionBox(boolean queued, double[] out) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        if (degraded && hullActive) {
            minX = hullMinX;
            minY = hullMinY;
            minZ = hullMinZ;
            maxX = hullMaxX;
            maxY = hullMaxY;
            maxZ = hullMaxZ;
        } else {
            for (int b = 0; b < branchCount; b++) {
                int o = b * STRIDE;
                double r = state[o + R];
                minX = Math.min(minX, state[o + X] - r);
                minY = Math.min(minY, state[o + Y] - r);
                minZ = Math.min(minZ, state[o + Z] - r);
                maxX = Math.max(maxX, state[o + X] + r);
                maxY = Math.max(maxY, state[o + Y] + r);
                maxZ = Math.max(maxZ, state[o + Z] + r);
                if (queued) {
                    minX = Math.min(minX, state[o + TX]);
                    minY = Math.min(minY, state[o + TY]);
                    minZ = Math.min(minZ, state[o + TZ]);
                    maxX = Math.max(maxX, state[o + TX]);
                    maxY = Math.max(maxY, state[o + TY]);
                    maxZ = Math.max(maxZ, state[o + TZ]);
                }
            }
        }
        if (queued) {
            for (long u = queueHead; u < queueTail; u++) {
                int slot = (int) u & queueMask;
                double x = targetX[slot] / 32.0D;
                double y = targetY[slot] / 32.0D;
                double z = targetZ[slot] / 32.0D;
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                maxZ = Math.max(maxZ, z);
            }
        }
        out[0] = minX;
        out[1] = minY;
        out[2] = minZ;
        out[3] = maxX;
        out[4] = maxY;
        out[5] = maxZ;
    }

    /**
     * The client may put the entity anywhere in this box of positions, off the path of its updates (a dismount places
     * the rider on its vehicle, {@code Entity.mountEntity(null)}): tracking is treated as lost ({@link #degraded}) with
     * the box in the hull, so hits are judged on the hull until the reconstruction resumes, with the hull's diagonal as
     * radius ({@link #RESYNC_TICKS}). {@code b}: min x, y, z, max x, y, z.
     */
    public void seatWithin(double[] b) {
        markDegraded();
        include(b[0], b[1], b[2], 0.0D);
        include(b[3], b[4], b[5], 0.0D);
        offPath = true;
    }

    /**
     * While {@link #degraded}: the box every hitbox the client can show lies in (the box of its possible positions,
     * grown by half the width, and by the height on top), in {@code out}. False, {@code out} unchanged, otherwise.
     */
    public boolean hullBox(Aabb out) {
        if (!degraded || !hullActive || !(hullMinX <= hullMaxX && hullMinY <= hullMaxY && hullMinZ <= hullMaxZ)) {
            return false;
        }
        out.set(hullMinX - halfWidth, hullMinY, hullMinZ - halfWidth, hullMaxX + halfWidth, hullMaxY + height,
                hullMaxZ + halfWidth);
        return true;
    }

    /** Writes the (unexpanded) hitbox of candidate {@code index} into {@code out}. */
    public Aabb branchBox(int index, Aabb out) {
        int o = index * STRIDE;
        double x = state[o + X];
        double y = state[o + Y];
        double z = state[o + Z];
        return out.set(x - halfWidth, y, z - halfWidth, x + halfWidth, y + height, z + halfWidth);
    }

    public double branchX(int index) {
        return state[index * STRIDE + X];
    }

    public double branchY(int index) {
        return state[index * STRIDE + Y];
    }

    public double branchZ(int index) {
        return state[index * STRIDE + Z];
    }

    /** Radius of candidate {@code index}: every position it stands for is within this distance of its center. */
    public double branchRadius(int index) {
        return state[index * STRIDE + R];
    }

    /** True if some candidate stands for a spread of positions larger than the merge tolerance. */
    public boolean lowResolution() {
        return maxRadius > MERGE_DISTANCE;
    }

    public double maxRadius() {
        return maxRadius;
    }

    /** True if updates were lost because the client fell too far behind; geometry must not be trusted. */
    public boolean degraded() {
        return degraded;
    }

    /** Number of queued updates that some branch has not applied yet. */
    public int pendingUpdates() {
        return (int) (queueTail - queueHead);
    }

    /** Server-side fixed-point (1/32 block) position, in outbound order. */
    public int serverFixedX() {
        return serverX;
    }

    public int serverFixedY() {
        return serverY;
    }

    public int serverFixedZ() {
        return serverZ;
    }

    public double serverX() {
        return serverX / 32.0D;
    }

    public double serverY() {
        return serverY / 32.0D;
    }

    public double serverZ() {
        return serverZ / 32.0D;
    }
}
