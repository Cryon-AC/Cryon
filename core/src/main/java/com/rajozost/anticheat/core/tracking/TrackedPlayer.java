package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.Arrays;

import static com.rajozost.anticheat.core.tracking.Generation.CLOCK;
import static com.rajozost.anticheat.core.tracking.Generation.ENCLOSE_SLACK;
import static com.rajozost.anticheat.core.tracking.Generation.INC_BITS;
import static com.rajozost.anticheat.core.tracking.Generation.INC_MASK;
import static com.rajozost.anticheat.core.tracking.Generation.R;
import static com.rajozost.anticheat.core.tracking.Generation.STRIDE;
import static com.rajozost.anticheat.core.tracking.Generation.TX;
import static com.rajozost.anticheat.core.tracking.Generation.TY;
import static com.rajozost.anticheat.core.tracking.Generation.TZ;
import static com.rajozost.anticheat.core.tracking.Generation.X;
import static com.rajozost.anticheat.core.tracking.Generation.Y;
import static com.rajozost.anticheat.core.tracking.Generation.Z;
import static com.rajozost.anticheat.core.tracking.Generation.enclose;
import static com.rajozost.anticheat.core.tracking.Generation.targetDistance;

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
 *
 * <h2>Skipped ticks</h2>
 * A client that skips idle ticks (1.9+) runs ticks without a flying packet; {@link EntityTracker#skippedTicks} follows
 * them as optional ticks. Each branch carries a skip clock ({@link Generation#CLOCK}, {@link SkippedTicks}): its ticks
 * so far against the arrival clock of the flying packets. A branch may only take a skipped tick while its clock allows one,
 * so the ticks a branch takes over any stretch never exceed what the time between those packets allows: skipped ticks
 * cannot pile up one packet at a time (until 2026-12-21 each packet could take as many as the last second allowed).
 */
public final class TrackedPlayer implements PickTarget {

    public static final int MAX_BRANCHES = 32;
    /** Branches closer than this are merged (the radius absorbs the difference). */
    public static final double MERGE_DISTANCE = 1.0e-3D;
    private static final int INITIAL_BRANCHES = 4;

    /** Steps per block of a modern server's relative move ({@code VecDeltaCodec}). */
    private static final double DELTA_STEPS = 4096.0D;
    /** 1.21.2+ snap a position sync farther than this from the shown position ({@code distanceToSqr > 4096}). */
    private static final double SNAP_DISTANCE_SQUARED = 4096.0D;

    private final int entityId;
    /** {@link #onPutOff}, and no teleport was written since. */
    private boolean putOff;
    /** {@code S0F} type of a tracked mob, or -1 for a player. */
    private final int mobType;
    final UpdateQueue queue = new UpdateQueue();
    private final EntitySize size;
    /** Only while {@link #degraded}. */
    private final ViewHull hull = new ViewHull();

    // Server-side position in outbound order, in blocks (what the client's next move adds to, after processing
    // everything). A 1.8 server's is a multiple of 1/32, which a double holds exactly.
    private double serverX;
    private double serverY;
    private double serverZ;

    /**
     * Branches: candidate client-side states at the end of the last simulated tick, {@link #STRIDE} doubles each in
     * one array (position, target, radius) plus one long each (updates applied and interpolation steps left).
     */
    int branchCount;
    double[] state = new double[INITIAL_BRANCHES * STRIDE];
    long[] key = new long[INITIAL_BRANCHES];
    /**
     * Where the next generation is built when ticked alone ({@link #tick(long, boolean)}); an {@link EntityTracker}
     * builds every entity's in one shared {@link Generation} instead, so this stays null there.
     */
    private Generation ownScratch;

    private boolean degraded;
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
    /** The branches' queues of steps for a 26.3+ viewer ({@link UpdateRules#queued}); null for every other. */
    QueueRows steps;
    private final long spawnSeq;

    /** Transaction sequence before the destroy packet, or -1 while alive in the client's world. */
    private long destroySeq = -1;
    /**
     * The view of a client that answers within its window, from the first tick on which this one held an answer beyond
     * it ({@link #startFresh}) until both show the same again. Kept for the next time.
     */
    private TrackedPlayer fresh;
    private boolean freshActive;
    private boolean attacked;

    /**
     * Creates the entity from a spawn packet. {@code spawnSeqBefore} is the last own transaction written before the
     * spawn; until the client has processed it, the entity is not in the client's world.
     */
    public TrackedPlayer(int entityId, int fixedX, int fixedY, int fixedZ, long spawnSeqBefore) {
        this(entityId, -1, fixedX, fixedY, fixedZ, spawnSeqBefore);
    }

    /** A mob of {@link MobSizes} type {@code mobType} (-1: a player), from its spawn packet. */
    public TrackedPlayer(int entityId, int mobType, int fixedX, int fixedY, int fixedZ, long spawnSeqBefore) {
        this(entityId, mobType, fixedX / 32.0D, fixedY / 32.0D, fixedZ / 32.0D, spawnSeqBefore);
    }

    /** As above from a modern server's spawn packet, whose position is in blocks. */
    static TrackedPlayer spawnedAt(int entityId, int mobType, double x, double y, double z, long spawnSeqBefore) {
        return new TrackedPlayer(entityId, mobType, x, y, z, spawnSeqBefore);
    }

    private TrackedPlayer(int entityId, int mobType, double x, double y, double z, long spawnSeqBefore) {
        this.entityId = entityId;
        this.mobType = mobType;
        this.size = new EntitySize(mobType);
        this.serverX = x;
        this.serverY = y;
        this.serverZ = z;
        branchCount = 1;
        state[X] = x;
        state[Y] = y;
        state[Z] = z;
        state[TX] = x;
        state[TY] = y;
        state[TZ] = z;
        state[R] = 0.0D;
        state[CLOCK] = Double.NEGATIVE_INFINITY;
        key[0] = 0L;
        this.spawnSeq = spawnSeqBefore;
    }

    public int entityId() {
        return entityId;
    }

    /** The flag byte from a spawn or {@code S1C} ({@link EntitySize#onFlags}). */
    public void onFlags(int flags, long seqBefore) {
        size.onFlags(flags, seqBefore);
        if (freshActive) {
            fresh.onFlags(flags, seqBefore);
        }
    }

    /** The flag byte last sent ({@link #onFlags}), 0 before any. */
    public int flags() {
        return size.flags;
    }

    /** Whether the viewer gives a sneaking player the crouching pose (1.14+); never for a mob. */
    public void setPoses(boolean on) {
        size.setPoses(on);
    }

    /** Whether the viewer shrinks a sneaking player to {@link EntitySize#SNEAKING_HEIGHT} (1.9-1.13.2); never a mob. */
    public void setShrinks(boolean on) {
        size.setShrinks(on);
    }

    /** The pose from a modern server's metadata ({@link EntitySize#onPose}). */
    public void onPose(int pose, long seqBefore) {
        size.onPose(pose, seqBefore);
        if (freshActive) {
            fresh.onPose(pose, seqBefore);
        }
    }

    /** The {@code scale} attribute ({@link ConnectionEvents#ATTRIBUTE_SCALE}), as {@link #onPose}. */
    public void onScale(double scale, long seqBefore) {
        size.onScale(scale, seqBefore);
        if (freshActive) {
            fresh.onScale(scale, seqBefore);
        }
    }

    /**
     * Writes the start of this entity in a trace or replay segment: its spawn at the server position. {@code blocks}: the
     * server sends positions in blocks ({@link ConnectionEvents#serverEntitySpawn}).
     */
    public void writeSpawn(ConnectionEvents out, long nanos, boolean blocks) {
        if (blocks) {
            out.serverEntitySpawn(nanos, entityId, mobType, serverX, serverY, serverZ);
        } else if (mobType < 0) {
            out.serverSpawnPlayer(nanos, entityId, serverFixedX(), serverFixedY(), serverFixedZ());
        } else {
            out.serverSpawnMob(nanos, entityId, mobType, serverFixedX(), serverFixedY(), serverFixedZ());
        }
    }

    /** Writes what decides its box after {@link #writeSpawn}: the flags or the pose and scale last sent. */
    public void writeSize(ConnectionEvents out, long nanos) {
        size.writeSize(out, nanos, entityId);
    }

    /** The least height the client may show the box with now ({@link EntitySize#certainHeight}). */
    public double certainHeight() {
        return size.certainHeight();
    }

    /**
     * The viewer's release ({@code Protocols}): how its client applies this entity's updates from now on (teleport
     * lift and near rule, rotation-only packets, interpolation rounding, far snaps, restated targets).
     */
    public void setVersion(int protocol) {
        setVersion(protocol, Protocols.V1_8);
    }

    /** As {@link #setVersion(int)} on a server of release {@code serverProtocol}. */
    void setVersion(int protocol, int serverProtocol) {
        queue.rules = UpdateRules.of(protocol, serverProtocol);
        if (queue.rules.queued != (steps != null) || steps != null && queue.rules.weighted != steps instanceof WeightRows) {
            queueSteps(queue.rules.queued);
        }
        size.setVersion(protocol);
    }

    /** Turns the queues of steps on or off for the branches there are ({@link QueueRows}). */
    private void queueSteps(boolean on) {
        if (!on) {
            steps = null;
            return;
        }
        QueueRows before = steps;
        steps = queue.rules.weighted ? new WeightRows(key.length, mobType >= 0) : new StepRows(key.length, mobType >= 0);
        for (int b = 0; b < branchCount; b++) {
            int o = b * STRIDE;
            for (int i = before == null ? -1 : before.stepCount(b) - 1; i >= 0; i--) {
                hold(state, o, before.stepEnd(b, i, 0), before.stepEnd(b, i, 1), before.stepEnd(b, i, 2), 0.0D);
            }
            if ((key[b] & INC_MASK) == 0L && state[o + R] == 0.0D) {
                steps.rest(b, state[o + X], state[o + Y], state[o + Z]);
                continue;
            }
            // Interpolating under the rules assumed until now: somewhere between there and its target.
            double r = Math.max(state[o + R], targetDistance(state, o, o));
            steps.fog(b, state[o + X], state[o + Y], state[o + Z], r, state[o + TX], state[o + TY], state[o + TZ],
                    UNKNOWN_WORK);
            state[o + R] = r;
            key[b] &= ~INC_MASK;
        }
    }

    /** Ticks of steps a queue that was not followed may have left: more than any burst that is not degraded. */
    private static final double UNKNOWN_WORK = 3.0D * QueueRows.MAX_STEPS;

    /** Whether the viewer walks a queue of steps (26.3+), whose fresh view is not followed ({@link #startFresh}). */
    public boolean queued() {
        return steps != null;
    }

    /** {@code S0F} type if this is a mob, -1 for a player. */
    public int mobType() {
        return mobType;
    }

    /** True once the client has certainly processed the spawn packet. */
    public boolean spawnedOnClient(long ackedSeq) {
        return ackedSeq > spawnSeq;
    }

    /** The last own transaction written before the spawn packet. */
    public long spawnSequence() {
        return spawnSeq;
    }

    /**
     * True if a client that answered the transactions up to {@code ackedSeq} surely has the entity: its spawn is
     * processed, and its destroy is not written, or the transaction written before it is not answered yet.
     */
    public boolean surelyOnClient(long ackedSeq) {
        return ackedSeq > spawnSeq && (destroySeq < 0L || ackedSeq < destroySeq);
    }

    /** The next move or position is a step of a 26.3+ server ({@link UpdateQueue#onStep}). */
    public void onStep(int ticks, boolean more) {
        queue.onStep(ticks, more);
    }

    /** Whether the update at hand is a step the client goes past: it walks no queue, and more of the packet follows. */
    private boolean goesPast() {
        return steps == null && queue.goesPast();
    }

    /** A 1.8 server's relative move, in 1/32 blocks. */
    public void onRelativeMove(int dx, int dy, int dz, long seq) {
        serverX += dx / 32.0D;
        serverY += dy / 32.0D;
        serverZ += dz / 32.0D;
        enqueue(UpdateQueue.KIND_MOVE, seq);
        mirror(UpdateQueue.KIND_MOVE, seq);
    }

    /**
     * A modern server's relative move, in 1/4096 blocks. An axis that moves is rounded to 1/4096 first, one that does
     * not keeps its exact position ({@code VecDeltaCodec.decode}).
     */
    void onDelta(int dx, int dy, int dz, long seq) {
        serverX = decode(serverX, dx);
        serverY = decode(serverY, dy);
        serverZ = decode(serverZ, dz);
        if (goesPast()) {
            return;
        }
        enqueue(UpdateQueue.KIND_MOVE, seq);
        mirror(UpdateQueue.KIND_MOVE, seq);
    }

    private static double decode(double base, int delta) {
        return delta == 0 ? base : (Math.round(base * DELTA_STEPS) + delta) / DELTA_STEPS;
    }

    /**
     * A rotation-only packet ({@code S16}) written after transaction {@code seq}: depending on the release it restarts
     * the interpolation towards the server position, the running target or the shown position
     * ({@link UpdateRules#rotationOnly}).
     */
    public void onRotation(long seq) {
        enqueue(UpdateQueue.KIND_ROTATION, seq);
        mirror(UpdateQueue.KIND_ROTATION, seq);
    }

    /**
     * The client puts the entity off a vehicle no model follows (a boat, a minecart, a seat of armor stands): it shows
     * it on top of that vehicle, wherever it is in view. Where that is stays unknown until the client handles the next
     * teleport, which a server writes first of all for an entity that rode ({@code EntityTrackerEntry}); from there the
     * entity moves on as after any other, so the uncertainty is gone with that teleport's 3 steps.
     */
    public void onPutOff() {
        putOff = true;
    }

    /** A 1.8 server's teleport, in 1/32 blocks. */
    public void onTeleport(int fixedX, int fixedY, int fixedZ, long seq) {
        onPosition(fixedX / 32.0D, fixedY / 32.0D, fixedZ / 32.0D, seq);
    }

    /** An absolute position in blocks that the following relative moves add to. */
    void onPosition(double x, double y, double z, long seq) {
        serverX = x;
        serverY = y;
        serverZ = z;
        onTarget(x, y, z, seq);
    }

    /**
     * An absolute position in blocks that the entity goes to, but that relative moves do not add to: a 1.21.2+
     * server's teleport of a vehicle, for its riders ({@code handleTeleportEntity} leaves the position codec alone).
     */
    void onTarget(double x, double y, double z, long seq) {
        if (goesPast()) {
            return;
        }
        boolean placed = putOff;
        putOff = false;
        byte kind = placed ? UpdateQueue.KIND_PLACED : UpdateQueue.KIND_TELEPORT;
        enqueue(kind, x, y, z, seq);
        mirror(kind, x, y, z, seq);
        // (A snap to the first place after a vehicle is in the ball of its steps.)
        if (!placed && queue.rules.teleportSnapsFar && mayBeFarFrom(x, y, z)) {
            // The client puts it there at once when it handles the update, not over 3 ticks: until the box of where
            // it can be is resolved again, hits are judged on that box.
            markDegraded();
        }
        if (queue.rules.teleportMayAddRotation) {
            enqueue(UpdateQueue.KIND_MAYBE_ROTATION, seq);
            mirror(UpdateQueue.KIND_MAYBE_ROTATION, seq);
        }
    }

    /**
     * Whether the client may show this entity more than 64 blocks from ({@code x}, {@code y}, {@code z}) when it
     * handles the update just queued: the farthest corner of the box of every branch (with its radius), every branch
     * target and every queued target. O(branches + queue), no allocation.
     */
    private boolean mayBeFarFrom(double x, double y, double z) {
        double far = 0.0D;
        if (hull.active) {
            far = farthest(hull.minX, hull.minY, hull.minZ, hull.maxX, hull.maxY, hull.maxZ, x, y, z);
        }
        for (int b = 0; b < branchCount && far <= SNAP_DISTANCE_SQUARED; b++) {
            int o = b * STRIDE;
            double r = state[o + R];
            far = Math.max(far, farthest(state[o + X] - r, state[o + Y] - r, state[o + Z] - r, state[o + X] + r,
                    state[o + Y] + r, state[o + Z] + r, x, y, z));
            far = Math.max(far, squared(state[o + TX] - x, state[o + TY] - y, state[o + TZ] - z));
            for (int i = steps == null ? -1 : steps.stepCount(b) - 1; i >= 0; i--) {
                far = Math.max(far, squared(steps.stepEnd(b, i, 0) - x, steps.stepEnd(b, i, 1) - y,
                        steps.stepEnd(b, i, 2) - z));
            }
        }
        for (long u = queue.head; u < queue.tail && far <= SNAP_DISTANCE_SQUARED; u++) {
            int slot = queue.slot(u);
            double r = queue.radius(slot);
            far = Math.max(far, r * r + squared(queue.x[slot] - x, queue.shownY(slot) - y,
                    queue.z[slot] - z));
        }
        return far > SNAP_DISTANCE_SQUARED;
    }

    private static double farthest(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                   double x, double y, double z) {
        return squared(Math.max(Math.abs(minX - x), Math.abs(maxX - x)), Math.max(Math.abs(minY - y),
                Math.abs(maxY - y)), Math.max(Math.abs(minZ - z), Math.abs(maxZ - z)));
    }

    static double squared(double dx, double dy, double dz) {
        return dx * dx + dy * dy + dz * dz;
    }

    public void onDestroy(long seq) {
        destroySeq = seq;
    }

    /** True once the client has certainly processed the destroy packet, so the entity can be forgotten. */
    public boolean removableAt(long ackedSeq) {
        return destroySeq >= 0 && ackedSeq > destroySeq;
    }

    /** The client sent an attack on this entity ({@link #attacked}). */
    public void onAttacked() {
        attacked = true;
    }

    /** True once the client attacked it; a mod may have taken an end crystal out of its world then. */
    public boolean attacked() {
        return attacked;
    }

    /** True once a destroy packet was written; the client may already have removed the entity. */
    public boolean destroyWritten() {
        return destroySeq >= 0;
    }

    private void enqueue(byte kind, long seq) {
        enqueue(kind, serverX, serverY, serverZ, seq);
    }

    private void enqueue(byte kind, double x, double y, double z, long seq) {
        if (queue.full()) {
            // The client is far behind; we can no longer reconstruct its view exactly.
            markDegraded();
            queue.head++;
            for (int b = 0; b < branchCount; b++) {
                if (key[b] >> INC_BITS < queue.head) {
                    key[b] = queue.head << INC_BITS | (key[b] & INC_MASK);
                }
            }
        }
        queue.add(kind, x, y, z, seq, steps != null);
        if (hull.active) {
            long u = queue.tail - 1L;
            if (steps != null) {
                hull.work = steps.workAfter(hull.work, queue.updateTicks(u));
            }
            hull.include(x, queue.updateY(u), z, queue.radius(queue.slot(u)));
        }
    }

    /**
     * From now on also follows the view of a client that answers within its window ({@link #tickFresh}), starting from
     * what this one shows: called before the first tick on which it holds an answer beyond the window. False when that
     * cannot be followed (lost updates; a 26.3 viewer's queue of steps).
     */
    boolean startFresh() {
        if (degraded || hull.active || steps != null) {
            return false;
        }
        if (fresh == null) {
            fresh = new TrackedPlayer(entityId, mobType, serverX, serverY, serverZ, spawnSeq);
        }
        fresh.copyFrom(this);
        freshActive = true;
        return true;
    }

    private void copyFrom(TrackedPlayer from) {
        size.copyFrom(from.size);
        serverX = from.serverX;
        serverY = from.serverY;
        serverZ = from.serverZ;
        queue.copyFrom(from.queue);
        if (key.length < from.branchCount) {
            growBranches(from.branchCount);
        }
        branchCount = from.branchCount;
        System.arraycopy(from.state, 0, state, 0, branchCount * STRIDE);
        System.arraycopy(from.key, 0, key, 0, branchCount);
        maxRadius = from.maxRadius;
        degraded = false;
        hull.active = false;
        cleanTicks = 0;
        offPath = false;
    }

    /** The update just queued, for {@link #fresh}. */
    private void mirror(byte kind, long seq) {
        mirror(kind, serverX, serverY, serverZ, seq);
    }

    private void mirror(byte kind, double x, double y, double z, long seq) {
        if (freshActive) {
            fresh.serverX = serverX;
            fresh.serverY = serverY;
            fresh.serverZ = serverZ;
            fresh.enqueue(kind, x, y, z, seq);
        }
    }

    /**
     * After this entity's own tick: the same tick for a client that had answered through {@code freshSeq} by then;
     * {@code held}: this one had not. Ends once both show the same.
     */
    void tickFresh(long freshSeq, boolean held, Generation next) {
        fresh.tick(freshSeq, false, next, false);
        if (degraded || fresh.degraded || !held && fresh.shows(this)) {
            freshActive = false;
        }
    }

    void endFresh() {
        freshActive = false;
    }

    /** Whether every branch here stands within {@link #MERGE_DISTANCE} of one of {@code other}'s on the same step. */
    private boolean shows(TrackedPlayer other) {
        if (branchCount != other.branchCount) {
            return false;
        }
        for (int b = 0; b < branchCount; b++) {
            int o = b * STRIDE;
            boolean found = false;
            for (int c = 0; c < other.branchCount && !found; c++) {
                int p = c * STRIDE;
                found = key[b] == other.key[c] && state[o + TX] == other.state[p + TX]
                        && state[o + TY] == other.state[p + TY] && state[o + TZ] == other.state[p + TZ]
                        && squared(state[o + X] - other.state[p + X], state[o + Y] - other.state[p + Y],
                        state[o + Z] - other.state[p + Z]) <= MERGE_DISTANCE * MERGE_DISTANCE;
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /**
     * What a client that answers within its window would show now, or null when this client's own view is no older.
     */
    public TrackedPlayer fresh() {
        return freshActive ? fresh : null;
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
        tick(ackedSeq, ackedSeq, coarse, next, optional);
    }

    /**
     * As {@link #tick(long, boolean, Generation, boolean)} for a tick the client ran at some acknowledged sequence from
     * {@code ackedLo} to {@code ackedHi} (a tick it may have run without a flying packet, somewhere since the last one):
     * the updates certainly processed by {@code ackedLo} are applied, and any prefix of those possibly processed by
     * {@code ackedHi} may be, so every acknowledged sequence in the range is covered.
     */
    void tick(long ackedLo, long ackedHi, boolean coarse, Generation next, boolean optional) {
        tick(ackedLo, ackedHi, coarse, next, optional, Double.POSITIVE_INFINITY, 0.0D);
    }

    /**
     * As {@link #tick(long, long, boolean, Generation, boolean)}; a branch only advances if its skip clock plus
     * {@code cost} stays within {@code allowance} ({@link SkippedTicks#allowance}), and its successors carry the clock
     * plus {@code cost}. A skipped tick costs a tick; any other costs nothing (allowance +infinity).
     */
    void tick(long ackedLo, long ackedHi, boolean coarse, Generation next, boolean optional, double allowance,
              double cost) {
        size.tick(ackedLo);
        // Updates are queued in wire order, so seqBefore is non-decreasing along the queue.
        long must = queue.writtenThrough(queue.head, ackedLo - 1L);
        long may = queue.writtenThrough(must, ackedHi);

        next.count = 0;
        next.groups = 0;
        if (optional) {
            for (int b = 0; b < branchCount; b++) {
                int o = b * STRIDE;
                if (steps != null) {
                    steps.keep(this, next, coarse, b, key[b] >> INC_BITS, state[o + CLOCK]);
                    continue;
                }
                if (!next.insert(coarse, state[o + X], state[o + Y], state[o + Z], state[o + TX], state[o + TY],
                        state[o + TZ], state[o + R], state[o + CLOCK], key[b])) {
                    markDegraded();
                }
            }
        }
        for (int b = 0; b < branchCount; b++) {
            if (state[b * STRIDE + CLOCK] + cost > allowance) {
                // The time since the flying packets this branch's ticks were counted against allows no more.
                continue;
            }
            long applied = key[b] >> INC_BITS;
            long lo = Math.max(applied, must);
            long hi = Math.max(applied, may);
            for (long count = lo; count <= hi; count++) {
                if (steps != null) {
                    if (queue.withinPacket(count)) {
                        continue;
                    }
                    steps.advance(this, next, coarse, b, applied, count, state[b * STRIDE + CLOCK] + cost, optional);
                } else {
                    emit(next, coarse, b, count, cost);
                }
            }
        }

        if (steps != null) {
            steps.thin(next);
        }
        // The next generation becomes the current one.
        int n = next.count;
        if (n > key.length) {
            growBranches(n);
        }
        System.arraycopy(next.state, 0, state, 0, n * STRIDE);
        System.arraycopy(next.key, 0, key, 0, n);
        if (steps != null) {
            steps.ensure(key.length);
            steps.adopt(next.steps(), n);
        }
        branchCount = n;
        maxRadius = 0.0D;
        long minApplied = Long.MAX_VALUE;
        for (int b = 0; b < n; b++) {
            maxRadius = Math.max(maxRadius, state[b * STRIDE + R]);
            minApplied = Math.min(minApplied, key[b] >> INC_BITS);
        }

        // Drop updates every branch has applied.
        if (minApplied != Long.MAX_VALUE && minApplied > queue.head) {
            queue.head = minApplied;
        }
        if (optional) {
            // Not certainly a tick: not counted among the clean ticks the resync waits for.
            return;
        }
        if (degraded && hull.active && minApplied == queue.tail) {
            hull.work = Math.max(0.0D, hull.work - 1.0D);
            if (++cleanTicks >= RESYNC_TICKS) {
                if (steps != null) {
                    resumeSteps(0.5D * hull.diagonal());
                } else if (branchCount == 1) {
                    // The client is somewhere in the box; from here on the distance shrinks with the interpolation.
                    // (At rest both have reached the shared target: nothing to add, unless the client was put off
                    // the path of the updates.)
                    if ((key[0] & INC_MASK) > 0 || offPath) {
                        state[R] = Math.max(state[R], hull.diagonal());
                    }
                } else {
                    double earliestClock = Double.POSITIVE_INFINITY;
                    for (int b = 0; b < branchCount; b++) {
                        earliestClock = Math.min(earliestClock, state[b * STRIDE + CLOCK]);
                    }
                    // Every branch has applied every update, but when the last ones were applied is not one known
                    // tick (a client that may skip ticks): the client has processed them all and is somewhere in the
                    // box. One branch at its centre that covers it, at rest until the next update: the client moves
                    // only towards a target in the box meanwhile, and from the next update on both step alike.
                    branchCount = 1;
                    state[X] = (hull.minX + hull.maxX) * 0.5D;
                    state[Y] = (hull.minY + hull.maxY) * 0.5D;
                    state[Z] = (hull.minZ + hull.maxZ) * 0.5D;
                    state[TX] = state[X];
                    state[TY] = state[Y];
                    state[TZ] = state[Z];
                    state[R] = 0.5D * hull.diagonal();
                    state[CLOCK] = earliestClock;
                    key[0] = queue.tail << INC_BITS;
                }
                maxRadius = state[R];
                degraded = false;
                hull.active = false;
                offPath = false;
                cleanTicks = 0;
            }
        } else {
            cleanTicks = 0;
        }
    }

    /**
     * As the end of {@link #tick} for a viewer with a queue of steps: the client has processed every update and is
     * somewhere in the hull, with steps left that end there too. One branch of fog ({@link QueueRows#fog}) with radius
     * {@code r}.
     */
    private void resumeSteps(double r) {
        double earliestClock = Double.POSITIVE_INFINITY;
        for (int b = 0; b < branchCount; b++) {
            earliestClock = Math.min(earliestClock, state[b * STRIDE + CLOCK]);
        }
        branchCount = 1;
        double x = (hull.minX + hull.maxX) * 0.5D;
        double y = (hull.minY + hull.maxY) * 0.5D;
        double z = (hull.minZ + hull.maxZ) * 0.5D;
        if (offPath) {
            steps.offPath(0, x, y, z, r + ENCLOSE_SLACK, hull.work);
            state[TX] = x;
            state[TY] = y;
            state[TZ] = z;
        } else {
            steps.fog(0, x, y, z, r + ENCLOSE_SLACK, serverX(), serverY(), serverZ(), hull.work);
            state[TX] = serverX();
            state[TY] = serverY();
            state[TZ] = serverZ();
        }
        state[X] = x;
        state[Y] = y;
        state[Z] = z;
        state[R] = r + ENCLOSE_SLACK;
        state[CLOCK] = earliestClock;
        key[0] = queue.tail << INC_BITS;
    }

    /**
     * The client may have run more ticks since the last simulated one than are about to be simulated (more ticks
     * without a flying packet than {@link EntityTracker#skippedTicks} follows one by one). Each of them only moved the
     * entity towards a target: a branch's own, or that of an update processed by {@code ackedHi} at the latest. So the
     * client of a branch whose skip clock allows them shows it somewhere between the branch (with its radius) and those
     * targets, and the branch becomes the smallest ball around them: it then stands for anywhere in it. The ticks
     * simulated next (optional ones over the range of acknowledged sequences, then the real one) apply every update
     * count and shrink the radius as the interpolation does; a client that took more steps towards a target is nearer to
     * it, and the target is in the ball. A branch at rest without a new update keeps the ball it has: no number of ticks
     * moves the entity, and nothing would shrink a larger ball until the next update. Covering the same balls again keeps
     * them (a ball around the box of a ball grows by up to sqrt(3) each time). O(branches + queue), no allocation;
     * {@code scratch} is overwritten.
     */
    void coverUnseenTicks(long ackedHi, double beyond, Generation scratch) {
        if (hull.active) {
            // The hull already holds every position the client can show.
            return;
        }
        if (steps != null) {
            for (int b = 0; b < branchCount; b++) {
                if (state[b * STRIDE + CLOCK] <= beyond) {
                    steps.unseenTicks(b);
                }
            }
            return;
        }
        // One ball around the targets of all those updates.
        double[] updates = scratch.state;
        boolean queued = false;
        for (long u = queue.head; u < queue.tail && queue.seqBefore[queue.slot(u)] <= ackedHi; u++) {
            int slot = queue.slot(u);
            double x = queue.x[slot];
            double y = queue.shownY(slot);
            double z = queue.z[slot];
            if (queued) {
                hold(updates, 0, x, y, z, 0.0D);
            } else {
                queued = true;
                updates[X] = x;
                updates[Y] = y;
                updates[Z] = z;
                updates[R] = 0.0D;
            }
        }
        for (int b = 0; b < branchCount; b++) {
            int o = b * STRIDE;
            if (state[o + CLOCK] > beyond) {
                // Its skip clock allows no more ticks than are followed one by one.
                continue;
            }
            hold(state, o, state[o + TX], state[o + TY], state[o + TZ], 0.0D);
            if (queued) {
                hold(state, o, updates[X], updates[Y], updates[Z], updates[R]);
            }
            maxRadius = Math.max(maxRadius, state[o + R]);
        }
    }

    /** Grows the ball at {@code o} to hold the ball of radius {@code r} around ({@code x}, {@code y}, {@code z}) too. */
    private static void hold(double[] s, int o, double x, double y, double z, double r) {
        enclose(s, o, x, y, z, r, Math.sqrt(squared(s[o + X] - x, s[o + Y] - y, s[o + Z] - z)));
    }

    /**
     * After the real tick of flying packet {@code now} ({@link SkippedTicks#clock}): every branch's skip clock is at
     * most this packet's (it counts as an anchor with no ticks taken since) and at least {@code floor}, the earliest
     * clock of the anchors still in the window, so a delay that grew long ago gives no skipped ticks for ever.
     * O(branches), no allocation.
     */
    void settleClock(double now, double floor) {
        for (int b = 0; b < branchCount; b++) {
            int o = b * STRIDE + CLOCK;
            state[o] = Math.max(Math.min(state[o], now), floor);
        }
    }

    /**
     * Tracking is lost: from now on the box of every position the client can show is kept (see {@link ViewHull}).
     * Uses the current generation of branches, which is complete when this is called (before its successors replace
     * it, or from {@link #enqueue} between ticks).
     */
    private void markDegraded() {
        degraded = true;
        cleanTicks = 0;
        if (hull.active) {
            return;
        }
        hull.start();
        for (int b = 0; b < branchCount; b++) {
            int o = b * STRIDE;
            hull.include(state[o + X], state[o + Y], state[o + Z], state[o + R]);
            hull.include(state[o + TX], state[o + TY], state[o + TZ], 0.0D);
        }
        for (int b = 0; steps != null && b < branchCount; b++) {
            hull.work = Math.max(hull.work, steps.mostWork(b));
            for (int i = steps.stepCount(b) - 1; i >= 0; i--) {
                hull.include(steps.stepEnd(b, i, 0), steps.stepEnd(b, i, 1), steps.stepEnd(b, i, 2), 0.0D);
            }
        }
        for (long u = queue.head; u < queue.tail; u++) {
            int slot = queue.slot(u);
            if (steps != null) {
                hull.work = steps.workAfter(hull.work, queue.updateTicks(u));
            }
            hull.include(queue.x[slot], queue.shownY(slot), queue.z[slot], queue.radius(slot));
        }
    }

    /**
     * The box of every position the client can show now, in {@code out} (min x, y, z, max x, y, z): the hull while
     * {@link #degraded}, else every branch with its radius, its target and every queued update, as {@link #markDegraded}
     * starts the hull. Written where a trace or replay segment starts ({@code traceEntityView}), since its spawn record
     * carries only the server position. O(branches + queue), no allocation.
     */
    public void viewBounds(double[] out) {
        emptyBox(out);
        if (hull.active) {
            hull.copyTo(out);
        }
        for (int b = 0; b < branchCount; b++) {
            int o = b * STRIDE;
            grow(out, state[o + X], state[o + Y], state[o + Z], state[o + R]);
            growTargets(out, b);
        }
        growQueued(out);
    }

    private static void emptyBox(double[] box) {
        for (int i = 0; i < 3; i++) {
            box[i] = Double.POSITIVE_INFINITY;
            box[i + 3] = Double.NEGATIVE_INFINITY;
        }
    }

    /** Grows the box by where branch {@code b} is on its way to. */
    private void growTargets(double[] box, int b) {
        int o = b * STRIDE;
        grow(box, state[o + TX], state[o + TY], state[o + TZ], 0.0D);
        for (int i = steps == null ? -1 : steps.stepCount(b) - 1; i >= 0; i--) {
            grow(box, steps.stepEnd(b, i, 0), steps.stepEnd(b, i, 1), steps.stepEnd(b, i, 2), 0.0D);
        }
    }

    private void growQueued(double[] box) {
        for (long u = queue.head; u < queue.tail; u++) {
            int slot = queue.slot(u);
            grow(box, queue.x[slot], queue.shownY(slot), queue.z[slot], queue.radius(slot));
        }
    }

    /** Grows the box (min x, y, z, max x, y, z) by the ball of radius {@code r} around a point. */
    private static void grow(double[] box, double x, double y, double z, double r) {
        box[0] = Math.min(box[0], x - r);
        box[1] = Math.min(box[1], y - r);
        box[2] = Math.min(box[2], z - r);
        box[3] = Math.max(box[3], x + r);
        box[4] = Math.max(box[4], y + r);
        box[5] = Math.max(box[5], z + r);
    }

    /**
     * A trace or replay segment starts with the entity already visible ({@code traceEntityView}, right after its spawn
     * record): the spawn put it at the server position, but the client shows it somewhere in this box, moving only
     * towards targets in it until the updates the replay follows arrive. The spawn's branch becomes the ball around
     * the box and the server position (as {@link #coverUnseenTicks} does), target and steps kept, so hits are judged
     * with that radius and it shrinks with the interpolation from the next update on. Starts from the spawn's state,
     * so a later box replaces an earlier one. No allocation.
     */
    public void viewWithin(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double sx = serverX;
        double sy = serverY;
        double sz = serverZ;
        double x0 = Math.min(minX, sx);
        double y0 = Math.min(minY, sy);
        double z0 = Math.min(minZ, sz);
        double x1 = Math.max(maxX, sx);
        double y1 = Math.max(maxY, sy);
        double z1 = Math.max(maxZ, sz);
        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;
        branchCount = 1;
        state[X] = (x0 + x1) * 0.5D;
        state[Y] = (y0 + y1) * 0.5D;
        state[Z] = (z0 + z1) * 0.5D;
        state[TX] = sx;
        state[TY] = sy;
        state[TZ] = sz;
        state[R] = 0.5D * Math.sqrt(dx * dx + dy * dy + dz * dz) + ENCLOSE_SLACK;
        maxRadius = state[R];
        if (steps != null) {
            steps.fog(0, state[X], state[Y], state[Z], state[R], sx, sy, sz, UNKNOWN_WORK);
        }
    }

    /**
     * Builds the successor of branch {@code b} with updates applied up to {@code count} into {@code next}, merging
     * where possible.
     */
    private void emit(Generation next, boolean coarse, int b, long count, double cost) {
        int o = b * STRIDE;
        EntityInterpolation.emit(this, next, coarse, state[o + X], state[o + Y], state[o + Z], state[o + TX], state[o + TY], state[o + TZ],
                state[o + R], state[o + CLOCK] + cost, (int) (key[b] & INC_MASK), key[b] >> INC_BITS, count);
    }

    /** Branch {@code b}'s position and radius into {@code out} from {@code at}. */
    void shown(int b, double[] out, int at) {
        copyShown(state, b * STRIDE, out, at);
    }

    static void copyShown(double[] s, int o, double[] out, int at) {
        out[at] = s[o + X];
        out[at + 1] = s[o + Y];
        out[at + 2] = s[o + Z];
        out[at + 3] = s[o + R];
    }

    /** No branch can stand for a view of the client any more ({@link #markDegraded}). */
    void lose() {
        markDegraded();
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

    /** Where a client with every update before {@code freshSeq} could show this entity ({@link FreshView#points}). */
    public int freshView(long freshSeq, long oldSeq, boolean withBranches, double[] out, int offset, int max) {
        return FreshView.points(this, freshSeq, oldSeq, withBranches, out, offset, max);
    }

    /** Half width of the box ({@code Entity.setPosition}): 0.3 for a player, the mob's own otherwise. */
    public double halfWidth() {
        return size.halfWidth;
    }

    /** Height of the box. */
    public double height() {
        return size.height;
    }

    /** Whether a modern server told this player's pose or scale: {@link #halfWidth} and {@link #height} are of those. */
    public boolean sized() {
        return size.sized();
    }

    /** Whether the client may still show an earlier pose or scale: the box is the larger of them. */
    public boolean sizeChanging() {
        return size.changing();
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
        if (degraded && hull.active) {
            hull.copyTo(out);
        } else {
            emptyBox(out);
            for (int b = 0; b < branchCount; b++) {
                int o = b * STRIDE;
                grow(out, state[o + X], state[o + Y], state[o + Z], state[o + R]);
                if (queued) {
                    growTargets(out, b);
                }
            }
        }
        if (queued) {
            growQueued(out);
        }
    }

    /**
     * The client may put the entity anywhere in this box of positions, off the path of its updates (a dismount places
     * the rider on its vehicle, {@code Entity.mountEntity(null)}): tracking is treated as lost ({@link #degraded}) with
     * the box in the hull, so hits are judged on the hull until the reconstruction resumes, with the hull's diagonal as
     * radius ({@link #RESYNC_TICKS}). {@code b}: min x, y, z, max x, y, z.
     */
    public void seatWithin(double[] b) {
        markDegraded();
        hull.include(b[0], b[1], b[2], 0.0D);
        hull.include(b[3], b[4], b[5], 0.0D);
        offPath = true;
    }

    /**
     * While {@link #degraded}: the box every hitbox the client can show lies in (the box of its possible positions,
     * grown by half the width, and by the height on top), in {@code out}. False, {@code out} unchanged, otherwise.
     */
    public boolean hullBox(Aabb out) {
        if (!degraded || !hull.active || hull.empty()) {
            return false;
        }
        double halfWidth = size.halfWidth;
        out.set(hull.minX - halfWidth, hull.minY, hull.minZ - halfWidth, hull.maxX + halfWidth,
                hull.maxY + size.height, hull.maxZ + halfWidth);
        return true;
    }

    /** Writes the (unexpanded) hitbox of candidate {@code index} into {@code out}. */
    public Aabb branchBox(int index, Aabb out) {
        int o = index * STRIDE;
        double x = state[o + X];
        double y = state[o + Y];
        double z = state[o + Z];
        double halfWidth = size.halfWidth;
        return out.set(x - halfWidth, y, z - halfWidth, x + halfWidth, y + size.height, z + halfWidth);
    }

    /** {@link #branchBox} with {@link #certainHeight}: the box the client shows at least. */
    public Aabb certainBox(int index, Aabb out) {
        branchBox(index, out);
        out.maxY = state[index * STRIDE + Y] + certainHeight();
        return out;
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
        return (int) (queue.tail - queue.head);
    }

    /** Server-side position in 1/32 blocks as a 1.8 server sends it, in outbound order. */
    public int serverFixedX() {
        return (int) Math.floor(serverX * 32.0D);
    }

    public int serverFixedY() {
        return (int) Math.floor(serverY * 32.0D);
    }

    public int serverFixedZ() {
        return (int) Math.floor(serverZ * 32.0D);
    }

    public double serverX() {
        return serverX;
    }

    public double serverY() {
        return serverY;
    }

    public double serverZ() {
        return serverZ;
    }
}
