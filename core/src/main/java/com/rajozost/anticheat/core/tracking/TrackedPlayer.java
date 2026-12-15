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

    private static final byte KIND_MOVE = 0;
    private static final byte KIND_TELEPORT = 1;

    private final int entityId;
    /** {@code S0F} type of a tracked mob, or -1 for a player. */
    private final int mobType;
    /** Box half width and height as the client's {@code Entity.setPosition} builds it. */
    private final double halfWidth;
    private final double height;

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

    // Branches: candidate client-side states at the end of the last simulated tick.
    private int branchCount;
    private double[] posX = new double[INITIAL_BRANCHES];
    private double[] posY = new double[INITIAL_BRANCHES];
    private double[] posZ = new double[INITIAL_BRANCHES];
    private double[] tgtX = new double[INITIAL_BRANCHES];
    private double[] tgtY = new double[INITIAL_BRANCHES];
    private double[] tgtZ = new double[INITIAL_BRANCHES];
    private int[] increments = new int[INITIAL_BRANCHES];
    private long[] applied = new long[INITIAL_BRANCHES];
    private double[] radius = new double[INITIAL_BRANCHES];

    // Scratch for the next generation of branches.
    private int nextCount;
    private double[] nPosX = new double[INITIAL_BRANCHES];
    private double[] nPosY = new double[INITIAL_BRANCHES];
    private double[] nPosZ = new double[INITIAL_BRANCHES];
    private double[] nTgtX = new double[INITIAL_BRANCHES];
    private double[] nTgtY = new double[INITIAL_BRANCHES];
    private double[] nTgtZ = new double[INITIAL_BRANCHES];
    private int[] nIncrements = new int[INITIAL_BRANCHES];
    private long[] nApplied = new long[INITIAL_BRANCHES];
    private double[] nRadius = new double[INITIAL_BRANCHES];

    private boolean degraded;
    /** The tick being simulated merges every compatible candidate (see {@link #tick(long, boolean)}). */
    private boolean coarse;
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
        this.height = mobType < 0 ? Aabb.PLAYER_HEIGHT : MobSizes.height(mobType);
        this.serverX = fixedX;
        this.serverY = fixedY;
        this.serverZ = fixedZ;
        double x = fixedX / 32.0D;
        double y = fixedY / 32.0D;
        double z = fixedZ / 32.0D;
        branchCount = 1;
        posX[0] = x;
        posY[0] = y;
        posZ[0] = z;
        tgtX[0] = x;
        tgtY[0] = y;
        tgtZ[0] = z;
        increments[0] = 0;
        applied[0] = 0;
        radius[0] = 0.0D;
        this.spawnSeq = spawnSeqBefore;
    }

    public int entityId() {
        return entityId;
    }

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
                if (applied[b] < queueHead) {
                    applied[b] = queueHead;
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
        this.coarse = coarse;
        // Updates are queued in wire order, so seqBefore is non-decreasing along the queue.
        long must = queueHead;
        while (must < queueTail && seqBefore[(int) must & queueMask] < ackedSeq) {
            must++;
        }
        long may = must;
        while (may < queueTail && seqBefore[(int) may & queueMask] <= ackedSeq) {
            may++;
        }

        nextCount = 0;
        for (int b = 0; b < branchCount; b++) {
            long lo = Math.max(applied[b], must);
            long hi = Math.max(applied[b], may);
            for (long count = lo; count <= hi; count++) {
                emit(b, count);
            }
        }

        // Swap generations.
        System.arraycopy(nPosX, 0, posX, 0, nextCount);
        System.arraycopy(nPosY, 0, posY, 0, nextCount);
        System.arraycopy(nPosZ, 0, posZ, 0, nextCount);
        System.arraycopy(nTgtX, 0, tgtX, 0, nextCount);
        System.arraycopy(nTgtY, 0, tgtY, 0, nextCount);
        System.arraycopy(nTgtZ, 0, tgtZ, 0, nextCount);
        System.arraycopy(nIncrements, 0, increments, 0, nextCount);
        System.arraycopy(nApplied, 0, applied, 0, nextCount);
        System.arraycopy(nRadius, 0, radius, 0, nextCount);
        branchCount = nextCount;
        maxRadius = 0.0D;
        for (int b = 0; b < branchCount; b++) {
            maxRadius = Math.max(maxRadius, radius[b]);
        }

        // Drop updates every branch has applied.
        long minApplied = Long.MAX_VALUE;
        for (int b = 0; b < branchCount; b++) {
            minApplied = Math.min(minApplied, applied[b]);
        }
        if (minApplied != Long.MAX_VALUE && minApplied > queueHead) {
            queueHead = minApplied;
        }
        if (degraded && hullActive && branchCount == 1 && applied[0] == queueTail) {
            if (++cleanTicks >= RESYNC_TICKS) {
                // The client is somewhere in the box; from here on the distance shrinks with the interpolation.
                double dx = hullMaxX - hullMinX;
                double dy = hullMaxY - hullMinY;
                double dz = hullMaxZ - hullMinZ;
                // (At rest both have reached the shared target: nothing to add.)
                if (increments[0] > 0) {
                    radius[0] = Math.max(radius[0], Math.sqrt(dx * dx + dy * dy + dz * dz));
                }
                maxRadius = radius[0];
                degraded = false;
                hullActive = false;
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
            include(posX[b], posY[b], posZ[b], radius[b]);
            include(tgtX[b], tgtY[b], tgtZ[b], 0.0D);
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

    /** Builds the successor of branch {@code b} with updates applied up to {@code count}, merging where possible. */
    private void emit(int b, long count) {
        double px = posX[b];
        double py = posY[b];
        double pz = posZ[b];
        double tx = tgtX[b];
        double ty = tgtY[b];
        double tz = tgtZ[b];
        double r = radius[b];
        int inc = increments[b];
        for (long u = applied[b]; u < count; u++) {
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
        if (inc > 0) {
            px = px + (tx - px) / (double) inc;
            py = py + (ty - py) / (double) inc;
            pz = pz + (tz - pz) / (double) inc;
            r = r * (1.0D - 1.0D / (double) inc);
            inc--;
        }

        int nearest = -1;
        double nearestDistance = Double.POSITIVE_INFINITY;
        double nearestSquared = Double.POSITIVE_INFINITY;
        for (int n = 0; n < nextCount; n++) {
            if (nApplied[n] != count || nIncrements[n] != inc
                    || nTgtX[n] != tx || nTgtY[n] != ty || nTgtZ[n] != tz) {
                continue;
            }
            double dx = nPosX[n] - px;
            double dy = nPosY[n] - py;
            double dz = nPosZ[n] - pz;
            double squared = dx * dx + dy * dy + dz * dz;
            // sqrt is monotonic: a candidate no closer in squares cannot be strictly nearer, so the root (the costly
            // part of this scan) is only taken when the square improves; the winner is the same as with a root each.
            if (squared < nearestSquared) {
                nearestSquared = squared;
                double d = Math.sqrt(squared);
                if (d < nearestDistance) {
                    nearestDistance = d;
                    nearest = n;
                }
            }
        }
        if (nearest >= 0 && (coarse || nearestDistance <= MERGE_DISTANCE || nextCount == MAX_BRANCHES)) {
            nRadius[nearest] = Math.max(nRadius[nearest], nearestDistance + r);
            return;
        }
        if (nextCount == MAX_BRANCHES) {
            // Nothing compatible to merge into: the reconstruction is no longer complete.
            markDegraded();
            return;
        }
        if (nextCount == nPosX.length) {
            growBranches();
        }
        nPosX[nextCount] = px;
        nPosY[nextCount] = py;
        nPosZ[nextCount] = pz;
        nTgtX[nextCount] = tx;
        nTgtY[nextCount] = ty;
        nTgtZ[nextCount] = tz;
        nIncrements[nextCount] = inc;
        nApplied[nextCount] = count;
        nRadius[nextCount] = r;
        nextCount++;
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

    /** Doubles both generations of branch arrays (never beyond {@link #MAX_BRANCHES}). */
    private void growBranches() {
        int capacity = Math.min(MAX_BRANCHES, nPosX.length * 2);
        posX = Arrays.copyOf(posX, capacity);
        posY = Arrays.copyOf(posY, capacity);
        posZ = Arrays.copyOf(posZ, capacity);
        tgtX = Arrays.copyOf(tgtX, capacity);
        tgtY = Arrays.copyOf(tgtY, capacity);
        tgtZ = Arrays.copyOf(tgtZ, capacity);
        increments = Arrays.copyOf(increments, capacity);
        applied = Arrays.copyOf(applied, capacity);
        radius = Arrays.copyOf(radius, capacity);
        nPosX = Arrays.copyOf(nPosX, capacity);
        nPosY = Arrays.copyOf(nPosY, capacity);
        nPosZ = Arrays.copyOf(nPosZ, capacity);
        nTgtX = Arrays.copyOf(nTgtX, capacity);
        nTgtY = Arrays.copyOf(nTgtY, capacity);
        nTgtZ = Arrays.copyOf(nTgtZ, capacity);
        nIncrements = Arrays.copyOf(nIncrements, capacity);
        nApplied = Arrays.copyOf(nApplied, capacity);
        nRadius = Arrays.copyOf(nRadius, capacity);
    }

    /**
     * Writes where this entity could be on a client that had processed every update written before own transaction
     * {@code freshSeq} (but none after it): a client whose downlink is not held. Points are x, y, z, radius in
     * {@code out} from {@code offset}; returns how many points were written, 0 when that client would see nothing
     * the current branches do not (no update before {@code freshSeq} is still queued), or -1 when more than
     * {@code max} points would be needed.
     *
     * <p>The entity interpolates towards each new target over 3 ticks, so a fresh client may show it anywhere between
     * the targets written in its last ~200 ms. Updates with {@code seqBefore >= oldSeq} are those; the last one before
     * them is the start of the path. With {@code withBranches} (the fresh client may still be interpolating from
     * where this client shows it now), the current branches are points too. Consecutive points are joined by
     * two samples whose radius spans the segment, so a box between them is covered. O(queue), no allocation.
     */
    public int freshView(long freshSeq, long oldSeq, boolean withBranches, double[] out, int offset, int max) {
        long end = queueHead;
        while (end < queueTail && seqBefore[(int) end & queueMask] < freshSeq) {
            end++;
        }
        long minApplied = Long.MAX_VALUE;
        for (int b = 0; b < branchCount; b++) {
            minApplied = Math.min(minApplied, applied[b]);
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
        int n = 0;
        double lx = Double.NaN;
        double ly = 0;
        double lz = 0;
        // Spread of the start of the first segment: the branches' distance from their centre (with their radius).
        double spread = 0.0D;
        if (withBranches) {
            for (int b = 0; b < branchCount; b++) {
                if (n == max) {
                    return -1;
                }
                int o = offset + 4 * n++;
                out[o] = posX[b];
                out[o + 1] = posY[b];
                out[o + 2] = posZ[b];
                out[o + 3] = radius[b];
            }
            if (branchCount > 0) {
                // The path towards the first target starts at whichever branch the fresh client shows: sample it from
                // the branches' centre, each sample grown by how far a branch can be from it.
                double cx = 0.0D;
                double cy = 0.0D;
                double cz = 0.0D;
                for (int b = 0; b < branchCount; b++) {
                    cx += posX[b];
                    cy += posY[b];
                    cz += posZ[b];
                }
                lx = cx / branchCount;
                ly = cy / branchCount;
                lz = cz / branchCount;
                for (int b = 0; b < branchCount; b++) {
                    double dx = posX[b] - lx;
                    double dy = posY[b] - ly;
                    double dz = posZ[b] - lz;
                    spread = Math.max(spread, Math.sqrt(dx * dx + dy * dy + dz * dz) + radius[b]);
                }
            }
        }
        for (long i = start; i < end; i++) {
            int slot = (int) i & queueMask;
            double x = targetX[slot] / 32.0D;
            double y = targetY[slot] / 32.0D;
            double z = targetZ[slot] / 32.0D;
            if (lx == lx && kinds[slot] == KIND_MOVE) {
                for (int k = 1; k <= 2; k++) {
                    if (n == max) {
                        return -1;
                    }
                    // Samples at a quarter and three quarters, each covering a quarter of the segment either way:
                    // together every point from one end to the other.
                    double t = (2 * k - 1) / 4.0D;
                    int o = offset + 4 * n++;
                    out[o] = lx + (x - lx) * t;
                    out[o + 1] = ly + (y - ly) * t;
                    out[o + 2] = lz + (z - lz) * t;
                    out[o + 3] = Math.sqrt((x - lx) * (x - lx) + (y - ly) * (y - ly) + (z - lz) * (z - lz)) / 4.0D
                            + spread;
                }
            }
            if (n == max) {
                return -1;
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

    /** Number of candidate client-side states for the current tick. */
    public int branchCount() {
        return branchCount;
    }

    /** Writes the (unexpanded) hitbox of candidate {@code index} into {@code out}. */
    public Aabb branchBox(int index, Aabb out) {
        double x = posX[index];
        double y = posY[index];
        double z = posZ[index];
        return out.set(x - halfWidth, y, z - halfWidth, x + halfWidth, y + height, z + halfWidth);
    }

    public double branchX(int index) {
        return posX[index];
    }

    public double branchY(int index) {
        return posY[index];
    }

    public double branchZ(int index) {
        return posZ[index];
    }

    /** Radius of candidate {@code index}: every position it stands for is within this distance of its center. */
    public double branchRadius(int index) {
        return radius[index];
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
