package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.geometry.Aabb;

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

    private static final byte KIND_MOVE = 0;
    private static final byte KIND_TELEPORT = 1;

    private final int entityId;

    // Server-side fixed-point position in outbound order (the client's serverPosX/Y/Z after processing everything).
    private int serverX;
    private int serverY;
    private int serverZ;

    // Update queue, indexed by absolute update number modulo capacity.
    private final byte[] kinds = new byte[QUEUE_CAPACITY];
    private final int[] targetX = new int[QUEUE_CAPACITY];
    private final int[] targetY = new int[QUEUE_CAPACITY];
    private final int[] targetZ = new int[QUEUE_CAPACITY];
    private final long[] seqBefore = new long[QUEUE_CAPACITY];
    private long queueHead; // lowest retained absolute index
    private long queueTail; // next absolute index

    // Branches: candidate client-side states at the end of the last simulated tick.
    private int branchCount;
    private final double[] posX = new double[MAX_BRANCHES];
    private final double[] posY = new double[MAX_BRANCHES];
    private final double[] posZ = new double[MAX_BRANCHES];
    private final double[] tgtX = new double[MAX_BRANCHES];
    private final double[] tgtY = new double[MAX_BRANCHES];
    private final double[] tgtZ = new double[MAX_BRANCHES];
    private final int[] increments = new int[MAX_BRANCHES];
    private final long[] applied = new long[MAX_BRANCHES];
    private final double[] radius = new double[MAX_BRANCHES];

    // Scratch for the next generation of branches.
    private int nextCount;
    private final double[] nPosX = new double[MAX_BRANCHES];
    private final double[] nPosY = new double[MAX_BRANCHES];
    private final double[] nPosZ = new double[MAX_BRANCHES];
    private final double[] nTgtX = new double[MAX_BRANCHES];
    private final double[] nTgtY = new double[MAX_BRANCHES];
    private final double[] nTgtZ = new double[MAX_BRANCHES];
    private final int[] nIncrements = new int[MAX_BRANCHES];
    private final long[] nApplied = new long[MAX_BRANCHES];
    private final double[] nRadius = new double[MAX_BRANCHES];

    private boolean degraded;
    private double maxRadius;
    private final long spawnSeq;

    /** Transaction sequence before the destroy packet, or -1 while alive in the client's world. */
    private long destroySeq = -1;

    /**
     * Creates the entity from a spawn packet. {@code spawnSeqBefore} is the last own transaction written before the
     * spawn; until the client has processed it, the entity is not in the client's world.
     */
    public TrackedPlayer(int entityId, int fixedX, int fixedY, int fixedZ, long spawnSeqBefore) {
        this.entityId = entityId;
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
        if (queueTail - queueHead == QUEUE_CAPACITY) {
            // The client is far behind; we can no longer reconstruct its view exactly.
            degraded = true;
            queueHead++;
            for (int b = 0; b < branchCount; b++) {
                if (applied[b] < queueHead) {
                    applied[b] = queueHead;
                }
            }
        }
        int slot = (int) (queueTail % QUEUE_CAPACITY);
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
        // Updates are queued in wire order, so seqBefore is non-decreasing along the queue.
        long must = queueHead;
        while (must < queueTail && seqBefore[(int) (must % QUEUE_CAPACITY)] < ackedSeq) {
            must++;
        }
        long may = must;
        while (may < queueTail && seqBefore[(int) (may % QUEUE_CAPACITY)] <= ackedSeq) {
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
        if (degraded && branchCount == 1 && applied[0] == queueTail && increments[0] == 0 && radius[0] == 0.0D) {
            degraded = false;
        }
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
            int slot = (int) (u % QUEUE_CAPACITY);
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
                        degraded = true;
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
        for (int n = 0; n < nextCount; n++) {
            if (nApplied[n] != count || nIncrements[n] != inc
                    || nTgtX[n] != tx || nTgtY[n] != ty || nTgtZ[n] != tz) {
                continue;
            }
            double dx = nPosX[n] - px;
            double dy = nPosY[n] - py;
            double dz = nPosZ[n] - pz;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d < nearestDistance) {
                nearestDistance = d;
                nearest = n;
            }
        }
        if (nearest >= 0 && (nearestDistance <= MERGE_DISTANCE || nextCount == MAX_BRANCHES)) {
            nRadius[nearest] = Math.max(nRadius[nearest], nearestDistance + r);
            return;
        }
        if (nextCount == MAX_BRANCHES) {
            // Nothing compatible to merge into: the reconstruction is no longer complete.
            degraded = true;
            return;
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

    /** Number of candidate client-side states for the current tick. */
    public int branchCount() {
        return branchCount;
    }

    /** Writes the (unexpanded) hitbox of candidate {@code index} into {@code out}. */
    public Aabb branchBox(int index, Aabb out) {
        return out.setPlayer(posX[index], posY[index], posZ[index]);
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
