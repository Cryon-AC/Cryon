package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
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
 *
 * <h2>Skipped ticks</h2>
 * A client that skips idle ticks (1.9+) runs ticks without a flying packet; {@link EntityTracker#skippedTicks} follows
 * them as optional ticks. Each branch carries a skip clock ({@link #CLOCK}, {@link SkippedTicks}): its ticks so far
 * against the arrival clock of the flying packets. A branch may only take a skipped tick while its clock allows one,
 * so the ticks a branch takes over any stretch never exceed what the time between those packets allows: skipped ticks
 * cannot pile up one packet at a time (until 2026-12-21 each packet could take as many as the last second allowed).
 */
public final class TrackedPlayer implements PickTarget {

    public static final int MAX_BRANCHES = 32;
    /** Branches closer than this are merged (the radius absorbs the difference). */
    public static final double MERGE_DISTANCE = 1.0e-3D;
    /** Rounding room of a ball whose centre {@link #enclose} moved. */
    static final double ENCLOSE_SLACK = 1.0e-9D;
    private static final int QUEUE_CAPACITY = 256;
    /**
     * Arrays start this small and double up to {@link #QUEUE_CAPACITY} / {@link #MAX_BRANCHES} only when a busy or
     * lagging entity needs it: a viewer keeps one of these per visible player, mostly with 1-3 branches and a few
     * queued updates (about 1 KB instead of 10 KB).
     */
    private static final int INITIAL_QUEUE = 16;
    private static final int INITIAL_BRANCHES = 4;

    /** Doubles per branch in {@link #state}: x, y, z, target x, y, z, radius, skip clock. */
    static final int STRIDE = 8;
    private static final int X = 0;
    private static final int Y = 1;
    private static final int Z = 2;
    private static final int TX = 3;
    private static final int TY = 4;
    private static final int TZ = 5;
    private static final int R = 6;
    /**
     * The branch's skip clock ({@link SkippedTicks}, nanoseconds): the earliest arrival of a flying packet so far, each
     * shifted by the ticks the branch took after it. A skipped tick costs {@link SkippedTicks#TICK_NANOS} and is only
     * taken while the clock stays within the allowance. Merged branches keep the earliest. -infinity: no limit yet.
     */
    private static final int CLOCK = 7;
    /** {@code 1 - 1/inc}: the radius factor of an interpolation step with {@code inc} steps left. */
    private static final double KEEP_2 = 1.0D - 1.0D / 2.0D;
    private static final double KEEP_3 = 1.0D - 1.0D / 3.0D;

    private static final byte KIND_MOVE = 0;
    private static final byte KIND_TELEPORT = 1;
    /** A rotation-only packet ({@code S16}, its own event from 2026-12-22; older traces carry it as a move of 0). */
    private static final byte KIND_ROTATION = 2;
    /**
     * The rotation-only packet ViaVersion 5.13+ may add right after a teleport to a 1.9-1.14.4 client
     * ({@link UpdateRules#teleportMayAddRotation}): both the client that got it and the one that did not are kept.
     */
    private static final byte KIND_MAYBE_ROTATION = 3;
    /** The first teleport after the client put the entity off a vehicle no model follows ({@link #onPutOff}). */
    private static final byte KIND_PLACED = 4;
    /**
     * The second half of a move too long for one packet of a 1.7-1.8 client ({@code RelativeMoveUtil}): ViaRewind sends
     * it from a task of its own, by when some of the server's next packets may be written.
     */
    private static final byte KIND_LATE_MOVE = 5;
    /** The most own transactions those may hold (at most two are written per server tick). */
    private static final int LATE_TRANSACTIONS = 2;
    /**
     * How far from that teleport the client may show it when it handles it: both that vehicle and the teleport's place
     * are in view, so more than any two such places are apart. Not a margin: gone after 3 interpolation steps.
     */
    static final double PUT_OFF_RADIUS = 1024.0D;
    /** The ball around a teleport with every position the client's near rule keeps: 1/32, 1/64 and 1/32 off it. */
    private static final double NEAR_RADIUS = 3.0D / 64.0D;
    /** {@code 1.0 / 3}: the first step of a release that interpolates by fraction ({@link UpdateRules#lerpsByFraction}). */
    private static final double THIRD = 1.0D / 3.0D;
    /**
     * A branch's key: the number of updates it applied, shifted by this, or'd with its steps left. Steps left are 0-3,
     * and on 26.4+ ({@link UpdateRules#stepped}) also {@link #STEPPED_B}, {@link #STEPPED_C}, {@link #STEPPED_D}.
     */
    private static final int INC_BITS = 3;
    private static final long INC_MASK = (1L << INC_BITS) - 1L;
    // 26.4+ SteppedInterpolationHandler under ViaVersion (one step of weight 3 per move, startImmediately; 3 ticks):
    // per tick advanceByWeight = totalWeight / remainingTicks, the position moves by advanceByWeight / weight of the way
    // left, or lands on the target when that is no less than the step's weight. A rotation-only packet adds a step of
    // the type's update interval (players 2, mobs 3) at the target and sets 3 ticks again. Phases with a step left:
    // 3, 2, 1 as before (1F / 3F, a half, then exactly on the target), and after a rotation-only packet:
    /** Weights (3, 2 + 0, 3): from 3 steps left; players {@code (5F / 3F) / 3F}, mobs (3, 3, 3) {@code 2F / 3F}. */
    private static final int STEPPED_B = 4;
    /** Players only, (3, 4, 3) after two: {@code (7F / 3F) / 3F}. Mobs land on the target ((3, 6, 3)). */
    private static final int STEPPED_C = 5;
    /** From 2 steps left: players (2, 2, 3) {@code (4F / 3F) / 2F}, mobs (2, 3, 3) {@code (5F / 3F) / 2F}. */
    private static final int STEPPED_D = 6;
    /** {@code 1F / 3F}: the first step of a 26.4+ move. */
    private static final double STEPPED_THIRD = (double) (1.0F / 3.0F);
    private static final double PLAYER_B = (double) ((1.0F * 5.0F / 3.0F) / 3.0F);
    private static final double PLAYER_C = (double) ((1.0F * 7.0F / 3.0F) / 3.0F);
    private static final double PLAYER_D = (double) ((1.0F * 4.0F / 3.0F) / 2.0F);
    private static final double MOB_B = (double) ((1.0F * 6.0F / 3.0F) / 3.0F);
    private static final double MOB_D = (double) ((1.0F * 5.0F / 3.0F) / 2.0F);
    /** Steps per block of a modern server's relative move ({@code VecDeltaCodec}). */
    private static final double DELTA_STEPS = 4096.0D;
    /** 1.21.2+ snap a position sync farther than this from the shown position ({@code distanceToSqr > 4096}). */
    private static final double SNAP_DISTANCE_SQUARED = 4096.0D;

    private final int entityId;
    /** How the viewer's release applies updates ({@link #setVersion}). */
    private UpdateRules rules = UpdateRules.V1_8;
    /** {@link #onPutOff}, and no teleport was written since. */
    private boolean putOff;
    /** {@link Protocols#BASE_REWOUND}: what the server moved it beyond {@link #serverX}, in 1/4096 blocks (-64 to 63). */
    private int restX;
    private int restY;
    private int restZ;
    /** {@code S0F} type of a tracked mob, or -1 for a player. */
    private final int mobType;
    /** Box half width and height as the client's {@code Entity.setPosition} builds it. */
    private double halfWidth;
    private double standingHeight;
    /** The height now: {@link #CROUCHING_HEIGHT} while the client certainly shows the crouching pose, else standing. */
    private double height;
    /** A 1.14+ player's box in the crouching pose ({@code Player.POSES}: 0.6 by 1.5F). */
    public static final double CROUCHING_HEIGHT = (double) 1.5F;
    /**
     * A box around every place a viewer before 1.14 may show a sleeping player at, 0.2 wide and up to 0.4 off the middle
     * of the bed's head where the server has it ({@code EntityPlayer.trySleep}).
     */
    private static final double BED_HALF_WIDTH = 0.5D;
    private static final double LYING_HEIGHT = (double) 0.2F;
    /** A sneaking player's box in 1.9-1.13.2 ({@code EntityPlayer.updateSize}). */
    public static final double SNEAKING_HEIGHT = (double) 1.65F;
    /** Flag byte last sent ({@link #onFlags}), the transaction before its last sneak change, and if that is acked. */
    private int flags;
    private long flagsSeq;
    private boolean flagsAcked = true;
    private boolean poses;
    /** The viewer's client shrinks sneaking players (1.9-1.13.2), and whether this one was ever shown sneaking. */
    private boolean shrinks;
    private boolean sneaked;
    /** A modern server's pose and scale of this entity ({@link #onPose}, {@link #onScale}), as last sent. */
    private int shownPose;
    private float scale = 1.0F;
    /** Whether the viewer's box follows them: {@link Protocols#boxFollowsPose}, {@link Protocols#hasRangeAndScale}. */
    private boolean followsPose = true;
    private boolean followsScale = true;
    /** While {@link #sizeSeq} is not negative: a pose or scale sent after that transaction may not be processed yet. */
    private long sizeSeq = -1L;
    /** The lowest height the client may show with those, 0 before any. */
    private double lowHeight;

    // Server-side position in outbound order, in blocks (what the client's next move adds to, after processing
    // everything). A 1.8 server's is a multiple of 1/32, which a double holds exactly.
    private double serverX;
    private double serverY;
    private double serverZ;

    // Update queue, indexed by absolute update number modulo its (power of two) length.
    private byte[] kinds = new byte[INITIAL_QUEUE];
    private double[] targetX = new double[INITIAL_QUEUE];
    private double[] targetY = new double[INITIAL_QUEUE];
    private double[] targetZ = new double[INITIAL_QUEUE];
    private long[] seqBefore = new long[INITIAL_QUEUE];
    /** The ticks a 26.3+ server gave each update ({@link #onStep}), or'd with {@link #MORE}; null before any did. */
    private byte[] ticks;
    private int queueMask = INITIAL_QUEUE - 1;
    private long queueHead; // lowest retained absolute index
    private long queueTail; // next absolute index

    /** {@link #onStep}: what the next update of this entity says of itself. */
    private byte nextTicks;
    /** The steps of the packet at hand that the viewer goes past ({@link #goesPast}), in 1/4096 blocks. */
    private int pastX;
    private int pastY;
    private int pastZ;
    /** In {@link #ticks}: the update after it is of the same packet, so the client handles both at once. */
    private static final int MORE = 0x80;
    private static final int TICKS = 0x7F;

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
    /** The branches' queues of steps for a 26.3+ viewer ({@link UpdateRules#queued}); null for every other. */
    private QueueRows steps;
    /** While the hull is kept for such a viewer: at most this many ticks of steps are left on the client. */
    private double hullWork;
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
        this.halfWidth = mobType < 0 ? Aabb.PLAYER_HALF_WIDTH : MobSizes.halfWidth(mobType);
        this.standingHeight = mobType < 0 ? Aabb.PLAYER_HEIGHT : MobSizes.height(mobType);
        this.height = standingHeight;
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
        sneaked |= (flags & SNEAKING) != 0;
        if (freshActive) {
            fresh.onFlags(flags, seqBefore);
        }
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

    /** Whether the viewer shrinks a sneaking player to {@link #SNEAKING_HEIGHT} (1.9-1.13.2); never a mob. */
    public void setShrinks(boolean on) {
        shrinks = on && mobType < 0;
    }

    /**
     * The pose from a modern server's metadata ({@link ConnectionEvents#serverEntityPose}), written after transaction
     * {@code seqBefore}. Until the client has certainly processed it, the box is the larger of both.
     */
    public void onPose(int pose, long seqBefore) {
        this.shownPose = pose;
        resize(seqBefore);
        if (freshActive) {
            fresh.onPose(pose, seqBefore);
        }
    }

    /** The {@code scale} attribute ({@link ConnectionEvents#ATTRIBUTE_SCALE}), as {@link #onPose}. */
    public void onScale(double scale, long seqBefore) {
        if (!followsScale) {
            return;
        }
        this.scale = (float) scale;
        resize(seqBefore);
        if (freshActive) {
            fresh.onScale(scale, seqBefore);
        }
    }

    private void resize(long seqBefore) {
        if (mobType >= 0) {
            return;
        }
        double low = sizeSeq < 0L ? height : lowHeight;
        halfWidth = Math.max(halfWidth, posedHalfWidth());
        height = Math.max(height, posedHeight());
        lowHeight = Math.min(low, posedHeight());
        sizeSeq = Math.max(seqBefore, 0L);
    }

    /** The client shows the last pose and scale: exactly their box. */
    private void settleSize() {
        sizeSeq = -1L;
        halfWidth = posedHalfWidth();
        height = posedHeight();
        lowHeight = height;
    }

    /** {@code EntityDimensions} of {@code Avatar.POSES}, scaled as {@code LivingEntity.getDimensions} does. */
    private double posedHalfWidth() {
        if (!followsPose) {
            return shownPose == ConnectionEvents.POSE_SLEEPING ? BED_HALF_WIDTH : Aabb.PLAYER_HALF_WIDTH;
        }
        return (double) ((fixedBox() ? 0.2F : 0.6F * scale) / 2.0F);
    }

    private double posedHeight() {
        if (!followsPose) {
            return standingHeight;
        }
        if (fixedBox()) {
            return (double) 0.2F;
        }
        boolean low = shownPose == ConnectionEvents.POSE_FALL_FLYING || shownPose == ConnectionEvents.POSE_SWIMMING
                || shownPose == ConnectionEvents.POSE_SPIN_ATTACK;
        return (double) ((low ? 0.6F : shownPose == ConnectionEvents.POSE_CROUCHING ? 1.5F : 1.8F) * scale);
    }

    private boolean fixedBox() {
        return shownPose == ConnectionEvents.POSE_SLEEPING || shownPose == ConnectionEvents.POSE_DYING;
    }

    /**
     * Writes the start of this entity in a trace or replay segment: its spawn at the server position. {@code blocks}: the
     * server sends positions in blocks ({@link ConnectionEvents#serverEntitySpawn}).
     */
    public void writeSpawn(ConnectionEvents out, long nanos, boolean blocks) {
        if (blocks) {
            out.serverEntitySpawn(nanos, entityId, mobType, serverX, serverY, serverZ);
            if ((restX | restY | restZ) != 0) {
                out.serverEntityDelta(nanos, entityId, restX, restY, restZ, false);
            }
        } else if (mobType < 0) {
            out.serverSpawnPlayer(nanos, entityId, serverFixedX(), serverFixedY(), serverFixedZ());
        } else {
            out.serverSpawnMob(nanos, entityId, mobType, serverFixedX(), serverFixedY(), serverFixedZ());
        }
    }

    /** Writes what decides its box after {@link #writeSpawn}: the flags or the pose and scale last sent. */
    public void writeSize(ConnectionEvents out, long nanos) {
        if (flags != 0) {
            out.serverEntityFlags(nanos, entityId, flags);
        }
        if (shownPose != ConnectionEvents.POSE_STANDING) {
            out.serverEntityPose(nanos, entityId, shownPose);
        }
        if (scale != 1.0F) {
            out.serverEntityAttribute(nanos, entityId, ConnectionEvents.ATTRIBUTE_SCALE, scale);
        }
    }

    /**
     * The least height the client may show the box with now, for proofs that the box is in the way ({@link #height} is
     * the greatest, for proofs that a ray missed it). 1.14+: the crouching one from the sneak flag until the client has
     * certainly processed its end. 1.9-1.13.2 grow the box back only once it is free of blocks
     * ({@code EntityPlayer.updateSize}), which a box 1/32 inside the wall it stands at is not: the sneaking one from the
     * first sneak on.
     */
    public double certainHeight() {
        if (lowHeight != 0.0D) {
            // A modern server's pose and scale; a client before 1.14 may still have the box of an earlier pose.
            return followsPose ? lowHeight : LYING_HEIGHT;
        }
        if (poses) {
            return (flags & SNEAKING) != 0 || !flagsAcked ? CROUCHING_HEIGHT : standingHeight;
        }
        return shrinks && sneaked ? SNEAKING_HEIGHT : standingHeight;
    }

    private double pose() {
        return poses && flagsAcked && (flags & SNEAKING) != 0 ? CROUCHING_HEIGHT : standingHeight;
    }

    private static final int SNEAKING = 2;

    /**
     * The viewer's release ({@code Protocols}): how its client applies this entity's updates from now on (teleport
     * lift and near rule, rotation-only packets, interpolation rounding, far snaps, restated targets).
     */
    public void setVersion(int protocol) {
        setVersion(protocol, Protocols.V1_8);
    }

    /** As {@link #setVersion(int)} on a server of release {@code serverProtocol}. */
    void setVersion(int protocol, int serverProtocol) {
        boolean wasRewound = rules.deltaBase == Protocols.BASE_REWOUND;
        rules = UpdateRules.of(protocol, serverProtocol);
        if (rules.deltaBase == Protocols.BASE_REWOUND && !wasRewound) {
            rewindPosition();
            if (branchCount == 1 && key[0] == 0L && queueTail == queueHead) {
                // As it spawned.
                state[X] = state[TX] = serverX;
                state[Y] = state[TY] = serverY;
                state[Z] = state[TZ] = serverZ;
            }
        }
        followsPose = Protocols.boxFollowsPose(protocol);
        followsScale = Protocols.hasRangeAndScale(protocol);
        if (rules.queued != (steps != null) || steps != null && rules.weighted != steps instanceof WeightRows) {
            queueSteps(rules.queued);
        }
        if (mobType >= 0) {
            // A mob's box is its type's in the viewer's release (MobSizes); a mob does not crouch.
            halfWidth = MobSizes.halfWidth(mobType, protocol);
            standingHeight = MobSizes.height(mobType, protocol);
            height = standingHeight;
        }
    }

    /** Turns the queues of steps on or off for the branches there are ({@link QueueRows}). */
    private void queueSteps(boolean on) {
        if (!on) {
            steps = null;
            return;
        }
        QueueRows before = steps;
        steps = rules.weighted ? new WeightRows(key.length, mobType >= 0) : new StepRows(key.length, mobType >= 0);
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

    /** Ticks ViaVersion gives a move or a position sync of an older server ({@code EntityPacketRewriter26_3}). */
    private static final float VIA_TICKS = 3.0F;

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

    /**
     * The next move or position of this entity is a step of {@code ticks} ticks of a 26.3+ server, and with {@code more}
     * the one after it is of the same packet. A viewer that queues steps ({@link UpdateRules#queued}) walks each; every
     * other goes to the last one, as ViaBackwards tells it.
     */
    public void onStep(int ticks, boolean more) {
        nextTicks = (byte) (Math.max(1, Math.min(TICKS, ticks)) | (more ? MORE : 0));
    }

    /** Whether the update at hand is a step the client goes past: it walks no queue, and more of the packet follows. */
    private boolean goesPast() {
        if (steps != null || (nextTicks & MORE) == 0) {
            return false;
        }
        nextTicks = 0;
        return true;
    }

    /** A 1.8 server's relative move, in 1/32 blocks. */
    public void onRelativeMove(int dx, int dy, int dz, long seq) {
        serverX += dx / 32.0D;
        serverY += dy / 32.0D;
        serverZ += dz / 32.0D;
        enqueue(KIND_MOVE, seq);
        mirror(KIND_MOVE, seq);
    }

    /**
     * A modern server's relative move, in 1/4096 blocks: added to the position as the viewer's release rounds it
     * ({@link Protocols#deltaBase}). The steps of one packet that a viewer goes past reach it as one move.
     */
    void onDelta(int dx, int dy, int dz, long seq) {
        if (goesPast()) {
            pastX += dx;
            pastY += dy;
            pastZ += dz;
            return;
        }
        if (rules.deltaBase == Protocols.BASE_REWOUND) {
            rewind(restX + dx + pastX, restY + dy + pastY, restZ + dz + pastZ, seq);
            pastX = pastY = pastZ = 0;
            return;
        }
        serverX = decode(serverX, dx + pastX);
        serverY = decode(serverY, dy + pastY);
        serverZ = decode(serverZ, dz + pastZ);
        pastX = pastY = pastZ = 0;
        enqueue(KIND_MOVE, seq);
        mirror(KIND_MOVE, seq);
    }

    /**
     * {@code RelativeMoveUtil.calculateRelativeMoves}: a move as ViaRewind sends it to a 1.7-1.8 client, in 1/32 blocks
     * per axis; one of 4 blocks or more on an axis as two packets, the first of about half of it.
     */
    private void rewind(int x, int y, int z, long seq) {
        int cx = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, x));
        int cy = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, y));
        int cz = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, z));
        int halfX = 0;
        int halfY = 0;
        int halfZ = 0;
        byte kind = KIND_MOVE;
        if (tooLong(cx) || tooLong(cy) || tooLong(cz)) {
            halfX = (byte) (cx / 256);
            halfY = (byte) (cy / 256);
            halfZ = (byte) (cz / 256);
            serverX += halfX / 32.0D;
            serverY += halfY / 32.0D;
            serverZ += halfZ / 32.0D;
            enqueue(kind, seq);
            mirror(kind, seq);
            kind = KIND_LATE_MOVE;
        }
        int sentX = (byte) nearest32(cx - halfX * 128);
        int sentY = (byte) nearest32(cy - halfY * 128);
        int sentZ = (byte) nearest32(cz - halfZ * 128);
        serverX += sentX / 32.0D;
        serverY += sentY / 32.0D;
        serverZ += sentZ / 32.0D;
        restX = x - (halfX + sentX) * 128;
        restY = y - (halfY + sentY) * 128;
        restZ = z - (halfZ + sentZ) * 128;
        enqueue(kind, seq);
        mirror(kind, seq);
    }

    private static boolean tooLong(int steps) {
        return steps > Byte.MAX_VALUE * 128 || steps < Byte.MIN_VALUE * 128;
    }

    /** {@code Math.round(steps / 128f)}. */
    private static int nearest32(int steps) {
        return steps + 64 >> 7;
    }

    private static double rewound(double position) {
        return Math.round(position * 32.0D) / 32.0D;
    }

    private double decode(double base, int delta) {
        if (delta == 0 && rules.deltaBase != Protocols.BASE_WHOLE) {
            return base;
        }
        double steps = base * DELTA_STEPS;
        return ((rules.deltaBase == Protocols.BASE_NEAREST ? Math.round(steps) : Math.floor(steps)) + delta)
                / DELTA_STEPS;
    }

    /**
     * A rotation-only packet ({@code S16}) written after transaction {@code seq}: depending on the release it restarts
     * the interpolation towards the server position, the running target or the shown position
     * ({@link UpdateRules#rotationOnly}).
     */
    public void onRotation(long seq) {
        if (rules.deltaBase == Protocols.BASE_WHOLE) {
            // Handled as a move of 0 (up to 1.14.4), and what the next move adds to (up to 1.16.1).
            serverX = decode(serverX, 0);
            serverY = decode(serverY, 0);
            serverZ = decode(serverZ, 0);
        }
        enqueue(KIND_ROTATION, seq);
        mirror(KIND_ROTATION, seq);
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
        if (rules.deltaBase == Protocols.BASE_REWOUND) {
            rewindPosition();
        }
        onTarget(serverX, serverY, serverZ, seq);
    }

    /** {@code Protocol1_9To1_8.DOUBLE_TO_INT_TIMES_32}, and nothing is left to send ({@code resetEntityOffset}). */
    private void rewindPosition() {
        serverX = rewound(serverX);
        serverY = rewound(serverY);
        serverZ = rewound(serverZ);
        restX = restY = restZ = 0;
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
        byte kind = placed ? KIND_PLACED : KIND_TELEPORT;
        enqueue(kind, x, y, z, seq);
        mirror(kind, x, y, z, seq);
        // (A snap to the first place after a vehicle is in the ball of its steps.)
        if (!placed && rules.teleportSnapsFar && mayBeFarFrom(x, y, z)) {
            // The client puts it there at once when it handles the update, not over 3 ticks: until the box of where
            // it can be is resolved again, hits are judged on that box.
            markDegraded();
        }
        if (rules.teleportMayAddRotation) {
            enqueue(KIND_MAYBE_ROTATION, seq);
            mirror(KIND_MAYBE_ROTATION, seq);
        }
    }

    /**
     * Whether the client may show this entity more than 64 blocks from ({@code x}, {@code y}, {@code z}) when it
     * handles the update just queued: the farthest corner of the box of every branch (with its radius), every branch
     * target and every queued target. O(branches + queue), no allocation.
     */
    private boolean mayBeFarFrom(double x, double y, double z) {
        double far = 0.0D;
        if (hullActive) {
            far = farthest(hullMinX, hullMinY, hullMinZ, hullMaxX, hullMaxY, hullMaxZ, x, y, z);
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
        for (long u = queueHead; u < queueTail && far <= SNAP_DISTANCE_SQUARED; u++) {
            int slot = (int) u & queueMask;
            double r = slotRadius(slot);
            far = Math.max(far, r * r + squared(targetX[slot] - x, clientTargetY(slot) - y,
                    targetZ[slot] - z));
        }
        return far > SNAP_DISTANCE_SQUARED;
    }

    private static double farthest(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                   double x, double y, double z) {
        return squared(Math.max(Math.abs(minX - x), Math.abs(maxX - x)), Math.max(Math.abs(minY - y),
                Math.abs(maxY - y)), Math.max(Math.abs(minZ - z), Math.abs(maxZ - z)));
    }

    private static double squared(double dx, double dy, double dz) {
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * The height the client moves towards for queued update {@code slot}: the server's, plus a 1.7.10
     * client's 1/64 on a teleport ({@link UpdateRules#teleportLift}).
     */
    private double clientTargetY(int slot) {
        double y = targetY[slot];
        return kinds[slot] == KIND_TELEPORT || kinds[slot] == KIND_PLACED ? y + rules.teleportLift : y;
    }

    /** How far from the target of queued update {@code slot} the client may show the entity until it has handled it. */
    private double slotRadius(int slot) {
        return kinds[slot] == KIND_PLACED ? PUT_OFF_RADIUS : 0.0D;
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
        byte step = steps == null ? 0 : nextTicks;
        nextTicks = 0;
        if (step != 0 && ticks == null) {
            ticks = new byte[kinds.length];
        }
        if (queueTail - queueHead == kinds.length && kinds.length < QUEUE_CAPACITY) {
            growQueue();
        }
        if (queueTail - queueHead == QUEUE_CAPACITY) {
            // The client is far behind; we can no longer reconstruct its view exactly.
            markDegraded();
            queueHead++;
            for (int b = 0; b < branchCount; b++) {
                if (key[b] >> INC_BITS < queueHead) {
                    key[b] = queueHead << INC_BITS | (key[b] & INC_MASK);
                }
            }
        }
        int slot = (int) queueTail & queueMask;
        kinds[slot] = kind;
        targetX[slot] = x;
        targetY[slot] = y;
        targetZ[slot] = z;
        seqBefore[slot] = seq;
        if (ticks != null) {
            ticks[slot] = step;
        }
        queueTail++;
        if (hullActive) {
            if (steps != null) {
                hullWork = steps.workAfter(hullWork, updateTicks(queueTail - 1L));
            }
            include(x, clientTargetY(slot), z, slotRadius(slot));
        }
    }

    /**
     * From now on also follows the view of a client that answers within its window ({@link #tickFresh}), starting from
     * what this one shows: called before the first tick on which it holds an answer beyond the window. False when that
     * cannot be followed (lost updates; a 26.3 viewer's queue of steps).
     */
    boolean startFresh() {
        if (degraded || hullActive || steps != null) {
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
        rules = from.rules;
        halfWidth = from.halfWidth;
        standingHeight = from.standingHeight;
        height = from.height;
        flags = from.flags;
        flagsSeq = from.flagsSeq;
        flagsAcked = from.flagsAcked;
        poses = from.poses;
        shrinks = from.shrinks;
        sneaked = from.sneaked;
        shownPose = from.shownPose;
        scale = from.scale;
        followsPose = from.followsPose;
        followsScale = from.followsScale;
        sizeSeq = from.sizeSeq;
        lowHeight = from.lowHeight;
        serverX = from.serverX;
        serverY = from.serverY;
        serverZ = from.serverZ;
        if (kinds.length != from.kinds.length) {
            kinds = new byte[from.kinds.length];
            targetX = new double[from.kinds.length];
            targetY = new double[from.kinds.length];
            targetZ = new double[from.kinds.length];
            seqBefore = new long[from.kinds.length];
            queueMask = from.queueMask;
        }
        queueHead = from.queueHead;
        queueTail = from.queueTail;
        for (long u = queueHead; u < queueTail; u++) {
            int slot = (int) u & queueMask;
            kinds[slot] = from.kinds[slot];
            targetX[slot] = from.targetX[slot];
            targetY[slot] = from.targetY[slot];
            targetZ[slot] = from.targetZ[slot];
            seqBefore[slot] = from.seqBefore[slot];
        }
        if (key.length < from.branchCount) {
            growBranches(from.branchCount);
        }
        branchCount = from.branchCount;
        System.arraycopy(from.state, 0, state, 0, branchCount * STRIDE);
        System.arraycopy(from.key, 0, key, 0, branchCount);
        maxRadius = from.maxRadius;
        degraded = false;
        hullActive = false;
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
        if (sizeSeq >= 0L && sizeSeq < ackedLo) {
            settleSize();
        }
        if (!flagsAcked && flagsSeq < ackedLo) {
            flagsAcked = true;
            height = pose();
        }
        // Updates are queued in wire order, so seqBefore is non-decreasing along the queue.
        long must = queueHead;
        while (must < queueTail && writtenBefore((int) must & queueMask) < ackedLo) {
            must++;
        }
        long may = must;
        while (may < queueTail && seqBefore[(int) may & queueMask] <= ackedHi) {
            may++;
        }

        next.count = 0;
        next.groups = 0;
        if (optional) {
            for (int b = 0; b < branchCount; b++) {
                int o = b * STRIDE;
                if (steps != null) {
                    steps.keep(this, next, coarse, b, key[b] >> INC_BITS, state[o + CLOCK]);
                    continue;
                }
                insert(next, coarse, state[o + X], state[o + Y], state[o + Z], state[o + TX], state[o + TY],
                        state[o + TZ], state[o + R], state[o + CLOCK], key[b]);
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
                    if (withinPacket(count)) {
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
        if (minApplied != Long.MAX_VALUE && minApplied > queueHead) {
            queueHead = minApplied;
        }
        if (optional) {
            // Not certainly a tick: not counted among the clean ticks the resync waits for.
            return;
        }
        if (degraded && hullActive && minApplied == queueTail) {
            hullWork = Math.max(0.0D, hullWork - 1.0D);
            if (++cleanTicks >= RESYNC_TICKS) {
                double dx = hullMaxX - hullMinX;
                double dy = hullMaxY - hullMinY;
                double dz = hullMaxZ - hullMinZ;
                if (steps != null) {
                    resumeSteps(0.5D * Math.sqrt(dx * dx + dy * dy + dz * dz));
                } else if (branchCount == 1) {
                    // The client is somewhere in the box; from here on the distance shrinks with the interpolation.
                    // (At rest both have reached the shared target: nothing to add, unless the client was put off
                    // the path of the updates.)
                    if ((key[0] & INC_MASK) > 0 || offPath) {
                        state[R] = Math.max(state[R], Math.sqrt(dx * dx + dy * dy + dz * dz));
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
                    state[X] = (hullMinX + hullMaxX) * 0.5D;
                    state[Y] = (hullMinY + hullMaxY) * 0.5D;
                    state[Z] = (hullMinZ + hullMaxZ) * 0.5D;
                    state[TX] = state[X];
                    state[TY] = state[Y];
                    state[TZ] = state[Z];
                    state[R] = 0.5D * Math.sqrt(dx * dx + dy * dy + dz * dz);
                    state[CLOCK] = earliestClock;
                    key[0] = queueTail << INC_BITS;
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
        double x = (hullMinX + hullMaxX) * 0.5D;
        double y = (hullMinY + hullMaxY) * 0.5D;
        double z = (hullMinZ + hullMaxZ) * 0.5D;
        if (offPath) {
            steps.offPath(0, x, y, z, r + ENCLOSE_SLACK, hullWork);
            state[TX] = x;
            state[TY] = y;
            state[TZ] = z;
        } else {
            steps.fog(0, x, y, z, r + ENCLOSE_SLACK, serverX(), serverY(), serverZ(), hullWork);
            state[TX] = serverX();
            state[TY] = serverY();
            state[TZ] = serverZ();
        }
        state[X] = x;
        state[Y] = y;
        state[Z] = z;
        state[R] = r + ENCLOSE_SLACK;
        state[CLOCK] = earliestClock;
        key[0] = queueTail << INC_BITS;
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
        if (hullActive) {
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
        for (long u = queueHead; u < queueTail && seqBefore[(int) u & queueMask] <= ackedHi; u++) {
            int slot = (int) u & queueMask;
            double x = targetX[slot];
            double y = clientTargetY(slot);
            double z = targetZ[slot];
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
        hullWork = 0.0D;
        for (int b = 0; steps != null && b < branchCount; b++) {
            hullWork = Math.max(hullWork, steps.mostWork(b));
            for (int i = steps.stepCount(b) - 1; i >= 0; i--) {
                include(steps.stepEnd(b, i, 0), steps.stepEnd(b, i, 1), steps.stepEnd(b, i, 2), 0.0D);
            }
        }
        for (long u = queueHead; u < queueTail; u++) {
            int slot = (int) u & queueMask;
            if (steps != null) {
                hullWork = steps.workAfter(hullWork, updateTicks(u));
            }
            include(targetX[slot], clientTargetY(slot), targetZ[slot], slotRadius(slot));
        }
    }

    /**
     * The box of every position the client can show now, in {@code out} (min x, y, z, max x, y, z): the hull while
     * {@link #degraded}, else every branch with its radius, its target and every queued update, as {@link #markDegraded}
     * starts the hull. Written where a trace or replay segment starts ({@code traceEntityView}), since its spawn record
     * carries only the server position. O(branches + queue), no allocation.
     */
    public void viewBounds(double[] out) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        if (hullActive) {
            minX = hullMinX;
            minY = hullMinY;
            minZ = hullMinZ;
            maxX = hullMaxX;
            maxY = hullMaxY;
            maxZ = hullMaxZ;
        }
        for (int b = 0; b < branchCount; b++) {
            int o = b * STRIDE;
            double r = state[o + R];
            minX = Math.min(minX, Math.min(state[o + X] - r, state[o + TX]));
            minY = Math.min(minY, Math.min(state[o + Y] - r, state[o + TY]));
            minZ = Math.min(minZ, Math.min(state[o + Z] - r, state[o + TZ]));
            maxX = Math.max(maxX, Math.max(state[o + X] + r, state[o + TX]));
            maxY = Math.max(maxY, Math.max(state[o + Y] + r, state[o + TY]));
            maxZ = Math.max(maxZ, Math.max(state[o + Z] + r, state[o + TZ]));
            for (int i = steps == null ? -1 : steps.stepCount(b) - 1; i >= 0; i--) {
                minX = Math.min(minX, steps.stepEnd(b, i, 0));
                minY = Math.min(minY, steps.stepEnd(b, i, 1));
                minZ = Math.min(minZ, steps.stepEnd(b, i, 2));
                maxX = Math.max(maxX, steps.stepEnd(b, i, 0));
                maxY = Math.max(maxY, steps.stepEnd(b, i, 1));
                maxZ = Math.max(maxZ, steps.stepEnd(b, i, 2));
            }
        }
        for (long u = queueHead; u < queueTail; u++) {
            int slot = (int) u & queueMask;
            double x = targetX[slot];
            double y = clientTargetY(slot);
            double z = targetZ[slot];
            double r = slotRadius(slot);
            minX = Math.min(minX, x - r);
            minY = Math.min(minY, y - r);
            minZ = Math.min(minZ, z - r);
            maxX = Math.max(maxX, x + r);
            maxY = Math.max(maxY, y + r);
            maxZ = Math.max(maxZ, z + r);
        }
        out[0] = minX;
        out[1] = minY;
        out[2] = minZ;
        out[3] = maxX;
        out[4] = maxY;
        out[5] = maxZ;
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
    private void emit(Generation next, boolean coarse, int b, long count, double cost) {
        int o = b * STRIDE;
        emit(next, coarse, state[o + X], state[o + Y], state[o + Z], state[o + TX], state[o + TY], state[o + TZ],
                state[o + R], state[o + CLOCK] + cost, (int) (key[b] & INC_MASK), key[b] >> INC_BITS, count);
    }

    /**
     * Applies updates {@code from} to {@code count} to a branch in the given state, steps it once and inserts it, as
     * the viewer's release does ({@link #rules}, docs/CLIENT-1.9.md "Other entities"):
     *
     * <ul>
     *   <li>A move targets the server position with 3 steps.</li>
     *   <li>A teleport too, its height lifted on 1.7 ({@link UpdateRules#teleportLift}). On 1.8-1.16.1 one within 1/32
     *       (y: 1/64) of the client's position keeps that position as the target, so the client stays where it is. A
     *       branch with a radius stands for positions within it: if all of them are near, each stays where it is, so
     *       the branch keeps its radius (no steps left: 0, which moves nothing, as steps towards itself do); if only
     *       some are, both successors are built, the staying and the moving one.</li>
     *   <li>The first teleport after a vehicle of unknown place comes from anywhere in view ({@link #onPutOff}).</li>
     *   <li>A rotation-only packet targets the server position, the shown position (the entity stops) or the running
     *       target ({@link UpdateRules#rotationOnly}); on 26.4+ it speeds up the rest of the way ({@link
     *       #steppedRotation}).</li>
     *   <li>26.4+ steps by float fractions and lands exactly on the target ({@link #steppedFraction}).</li>
     *   <li>ViaVersion's possible rotation-only packet after a teleport: both successors.</li>
     *   <li>1.21.9+: an update that restates the running target changes nothing if its rotation is the same too, which
     *       is not known for a move without delta or a teleport: both successors.</li>
     * </ul>
     * Recursion only where both successors are built.
     */
    private void emit(Generation next, boolean coarse, double px, double py, double pz, double tx, double ty,
                      double tz, double r, double clock, int inc, long from, long count) {
        UpdateRules rules = this.rules;
        for (long u = from; u < count; u++) {
            int slot = (int) u & queueMask;
            byte kind = kinds[slot];
            double ux = targetX[slot];
            double uy = clientTargetY(slot);
            double uz = targetZ[slot];
            if (kind == KIND_PLACED) {
                // From wherever its vehicle was: the ball around the new place holds it, there or on its way there.
                if (rules.nearTeleportStays) {
                    emit(next, coarse, ux, uy, uz, ux, uy, uz, NEAR_RADIUS, clock, 0, u + 1, count);
                }
                px = tx = ux;
                py = ty = uy;
                pz = tz = uz;
                r = PUT_OFF_RADIUS;
                inc = 3;
                continue;
            }
            if (kind == KIND_MAYBE_ROTATION) {
                // Sent: restarts towards the teleport's position (a rotation-only packet up to 1.14.4). Or not.
                emit(next, coarse, px, py, pz, ux, uy, uz, r, clock, 3, u + 1, count);
                continue;
            }
            if (kind == KIND_ROTATION) {
                int rule = rules.rotationOnly;
                if (rule == Protocols.ROTATION_STEPPED) {
                    inc = steppedRotation(inc);
                    continue;
                }
                if (rule == Protocols.ROTATION_TO_SERVER) {
                    tx = ux;
                    ty = uy;
                    tz = uz;
                    inc = 3;
                } else if (rule == Protocols.ROTATION_TO_TARGET && inc > 0) {
                    inc = 3;
                } else {
                    // Towards where it is shown: it stays (a ball's positions each stay where they are).
                    tx = px;
                    ty = py;
                    tz = pz;
                    inc = r > 0.0D ? 0 : 3;
                }
                continue;
            }
            if (kind == KIND_TELEPORT && rules.nearTeleportStays) {
                double ax = Math.abs(px - ux);
                double ay = Math.abs(py - uy);
                double az = Math.abs(pz - uz);
                boolean nearTeleport = ax < 0.03125D && ay < 0.015625D && az < 0.03125D;
                if (r > 0.0D) {
                    boolean surelyNear = ax < 0.03125D - r && ay < 0.015625D - r && az < 0.03125D - r;
                    boolean surelyFar = ax >= 0.03125D + r || ay >= 0.015625D + r || az >= 0.03125D + r;
                    if (!surelyNear && !surelyFar) {
                        // The positions it stands for take different sides of the client's test: the near ones stay.
                        emit(next, coarse, px, py, pz, px, py, pz, r, clock, 0, u + 1, count);
                    }
                    nearTeleport = surelyNear;
                }
                if (nearTeleport) {
                    tx = px;
                    ty = py;
                    tz = pz;
                    inc = r > 0.0D ? 0 : 3;
                    continue;
                }
            }
            if (rules.keepsRestatedTarget && inc > 0 && ux == tx && uy == ty && uz == tz) {
                // Restates the running target: a move without rotation (or a teleport with the same rotation) changes
                // nothing, one with a new rotation restarts the steps.
                emit(next, coarse, px, py, pz, tx, ty, tz, r, clock, 3, u + 1, count);
                continue;
            }
            tx = ux;
            ty = uy;
            tz = uz;
            inc = 3;
        }
        // One interpolation step: p + (t - p) / inc (1.20.2+: p + (1 / inc) * (t - p)) and r * (1 - 1 / inc). Dividing
        // by 1 or 2 is exact and so is multiplying by 1/2 or 1, so those take the cheap form with the same result in
        // both; only a third rounds differently.
        if (rules.stepped && inc != 0) {
            double a = steppedFraction(inc);
            if (a >= 1.0D) {
                // The step's whole weight: exactly on the target.
                px = tx;
                py = ty;
                pz = tz;
                r = 0.0D;
                inc = 0;
            } else {
                px = px + a * (tx - px);
                py = py + a * (ty - py);
                pz = pz + a * (tz - pz);
                r = r * (1.0D - a);
                inc = inc == 3 ? 2 : 1;
            }
        } else if (inc == 3) {
            if (rules.lerpsByFraction) {
                px = px + THIRD * (tx - px);
                py = py + THIRD * (ty - py);
                pz = pz + THIRD * (tz - pz);
            } else {
                px = px + (tx - px) / 3.0D;
                py = py + (ty - py) / 3.0D;
                pz = pz + (tz - pz) / 3.0D;
            }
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
        insert(next, coarse, px, py, pz, tx, ty, tz, r, clock, count << INC_BITS | inc);
    }

    /** 26.4+: the share of the way left a branch with {@code inc} steps left moves in its next tick (1: all of it). */
    private double steppedFraction(int inc) {
        switch (inc) {
            case 3:
                return STEPPED_THIRD;
            case 2:
                return 0.5D;
            case STEPPED_B:
                return mobType < 0 ? PLAYER_B : MOB_B;
            case STEPPED_C:
                return PLAYER_C;
            case STEPPED_D:
                return mobType < 0 ? PLAYER_D : MOB_D;
            default:
                return 1.0D;
        }
    }

    /**
     * 26.4+: the steps left after a rotation-only packet. One that already lands on the target next tick, or at rest,
     * stays so; the others get there sooner.
     */
    private int steppedRotation(int inc) {
        switch (inc) {
            case 3:
                return STEPPED_B;
            case STEPPED_B:
                return mobType < 0 ? STEPPED_C : 1;
            case 2:
                return STEPPED_D;
            case 0:
                return 0;
            default:
                return 1;
        }
    }

    /**
     * Adds a successor with key {@code k} to {@code next}, merging it into a compatible one where possible: one within
     * {@link #MERGE_DISTANCE} (the earlier skip clock is kept: the same view reached with fewer ticks may take more),
     * else with {@code coarse} the nearest with the same skip clock (a merged ball of views that took different
     * numbers of skipped ticks would let the ones that took more take more again), else, when full, the nearest.
     */
    private void insert(Generation next, boolean coarse, double px, double py, double pz, double tx, double ty,
                        double tz, double r, double clock, long k) {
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
        int same = -1;
        double sameDistance = Double.POSITIVE_INFINITY;
        if (group >= 0) {
            int[] link = next.link;
            double nearestSquared = Double.POSITIVE_INFINITY;
            double sameSquared = Double.POSITIVE_INFINITY;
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
                // The nearest with the same skip clock is used only by the coarse merge.
                if (coarse && squared < sameSquared && ns[no + CLOCK] == clock) {
                    sameSquared = squared;
                    double d = Math.sqrt(squared);
                    if (d < sameDistance) {
                        sameDistance = d;
                        same = m;
                    }
                }
            }
        }
        int count0 = next.count;
        int into = -1;
        double intoDistance = 0.0D;
        if (nearest >= 0 && (nearestDistance <= MERGE_DISTANCE || count0 == MAX_BRANCHES && !(coarse && same >= 0))) {
            into = nearest;
            intoDistance = nearestDistance;
        } else if (coarse && same >= 0) {
            into = same;
            intoDistance = sameDistance;
        }
        if (into >= 0) {
            int io = into * STRIDE;
            enclose(ns, io, px, py, pz, r, intoDistance);
            ns[io + CLOCK] = Math.min(ns[io + CLOCK], clock);
            return;
        }
        if (count0 == MAX_BRANCHES && group < 0) {
            // Full: each kind becomes one branch, and if that leaves no room, kinds that differ only in steps left
            // become one at rest ({@link #compact}).
            compact(next);
            count0 = next.count;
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
        ns[no + CLOCK] = clock;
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

    /**
     * Grows the ball of the branch at {@code o} to the smallest ball holding it and the ball of radius {@code r} around
     * ({@code x}, {@code y}, {@code z}), {@code d} from its centre: the centre moves towards the other ball. Both balls
     * share update count, steps left and target, so every point of the new ball steps on alike.
     */
    private static void enclose(double[] s, int o, double x, double y, double z, double r, double d) {
        double own = s[o + R];
        if (d + r <= own) {
            return;
        }
        if (d + own <= r) {
            s[o + X] = x;
            s[o + Y] = y;
            s[o + Z] = z;
            s[o + R] = r;
            return;
        }
        double radius = 0.5D * (d + own + r);
        double f = (radius - own) / d;
        s[o + X] += (x - s[o + X]) * f;
        s[o + Y] += (y - s[o + Y]) * f;
        s[o + Z] += (z - s[o + Z]) * f;
        // The moved centre is rounded: the slack keeps both balls inside.
        s[o + R] = radius + ENCLOSE_SLACK;
    }

    /**
     * Merges every merge group of {@code next} into its first member, whose ball grows to the smallest one holding it
     * and each other member in turn ({@link #enclose}; they share update count, steps left and target, so it shrinks as
     * they step on together). Leaves one branch per group, in group order. No allocation.
     */
    private static void compact(Generation next) {
        double[] ns = next.state;
        for (int g = 0; g < next.groups; g++) {
            int h = next.head[g] * STRIDE;
            double clock = ns[h + CLOCK];
            for (int m = next.link[next.head[g]]; m >= 0; m = next.link[m]) {
                int mo = m * STRIDE;
                enclose(ns, h, ns[mo + X], ns[mo + Y], ns[mo + Z], ns[mo + R], distance(ns, h, mo));
                clock = Math.min(clock, ns[mo + CLOCK]);
            }
            next.groupR[g] = ns[h + R];
            ns[h + CLOCK] = clock;
        }
        // A group is made with its first member, so head[g] >= g: moving the heads down in group order overwrites
        // only slots already read.
        for (int g = 0; g < next.groups; g++) {
            int from = next.head[g];
            if (from != g) {
                System.arraycopy(ns, from * STRIDE, ns, g * STRIDE, STRIDE);
                next.key[g] = next.key[from];
            }
            ns[g * STRIDE + R] = next.groupR[g];
            next.head[g] = g;
            next.tail[g] = g;
            next.link[g] = -1;
        }
        next.count = next.groups;
        if (next.count < MAX_BRANCHES) {
            return;
        }
        // Still full: branches with the same update count that differ in steps left or target (a near teleport keeps
        // the position as target) become one at rest (no steps left), whose ball holds both balls and both targets.
        // The client stands for one of them and moves only towards its target until its next update, so it stays in
        // the ball; from the next update on both step alike. Then the branches are packed down and regrouped.
        int kept = 0;
        for (int i = 0; i < next.count; i++) {
            int io = i * STRIDE;
            if (next.key[i] < 0) {
                continue;
            }
            for (int j = i + 1; j < next.count; j++) {
                int jo = j * STRIDE;
                if (next.key[j] < 0 || next.key[j] >> INC_BITS != next.key[i] >> INC_BITS) {
                    continue;
                }
                double r = Math.max(ns[io + R], distance(ns, io, jo) + ns[jo + R]);
                r = Math.max(r, targetDistance(ns, io, io));
                r = Math.max(r, targetDistance(ns, io, jo));
                ns[io + R] = r;
                ns[io + CLOCK] = Math.min(ns[io + CLOCK], ns[jo + CLOCK]);
                next.key[i] = next.key[i] & ~INC_MASK;
                next.key[j] = -1L;
            }
            if (kept != i) {
                System.arraycopy(ns, io, ns, kept * STRIDE, STRIDE);
                next.key[kept] = next.key[i];
            }
            kept++;
        }
        next.count = kept;
        next.groups = 0;
        for (int b = 0; b < kept; b++) {
            int bo = b * STRIDE;
            int g = -1;
            for (int h = 0; h < next.groups; h++) {
                if (next.groupKey[h] == next.key[b] && next.groupTx[h] == ns[bo + TX] && next.groupTy[h] == ns[bo + TY]
                        && next.groupTz[h] == ns[bo + TZ]) {
                    g = h;
                    break;
                }
            }
            if (g < 0) {
                g = next.groups++;
                next.groupKey[g] = next.key[b];
                next.groupTx[g] = ns[bo + TX];
                next.groupTy[g] = ns[bo + TY];
                next.groupTz[g] = ns[bo + TZ];
                next.head[g] = b;
            } else {
                next.link[next.tail[g]] = b;
            }
            next.tail[g] = b;
            next.link[b] = -1;
        }
    }

    /** Distance from branch {@code ao}'s position to branch {@code bo}'s target. */
    private static double targetDistance(double[] ns, int ao, int bo) {
        double dx = ns[bo + TX] - ns[ao + X];
        double dy = ns[bo + TY] - ns[ao + Y];
        double dz = ns[bo + TZ] - ns[ao + Z];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static double distance(double[] ns, int ao, int bo) {
        double dx = ns[ao + X] - ns[bo + X];
        double dy = ns[ao + Y] - ns[bo + Y];
        double dz = ns[ao + Z] - ns[bo + Z];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** The last own transaction the update may have been written after. */
    private long writtenBefore(int slot) {
        return kinds[slot] == KIND_LATE_MOVE ? seqBefore[slot] + LATE_TRANSACTIONS : seqBefore[slot];
    }

    private static boolean moves(byte kind) {
        return kind == KIND_MOVE || kind == KIND_LATE_MOVE;
    }

    // For QueueRows.

    /** Whether queued update {@code u} only turns the entity. */
    boolean turnsOnly(long u) {
        byte kind = kinds[(int) u & queueMask];
        return kind == KIND_ROTATION || kind == KIND_MAYBE_ROTATION;
    }

    /** Update {@code u} is the first teleport after {@link #onPutOff}. */
    boolean placedAgain(long u) {
        return kinds[(int) u & queueMask] == KIND_PLACED;
    }

    /** The ticks update {@code u} is walked in, 0 for the type's update interval. */
    float updateTicks(long u) {
        int stated = ticks == null ? 0 : ticks[(int) u & queueMask] & TICKS;
        return stated != 0 || rules.statedSteps ? stated : VIA_TICKS;
    }

    /** The last step of the packet that starts with update {@code u}: {@code u} itself if it is the only one. */
    long lastOfPacket(long u) {
        while (ticks != null && (ticks[(int) u & queueMask] & MORE) != 0 && u + 1L < queueTail) {
            u++;
        }
        return u;
    }

    /** Whether updates {@code count - 1} and {@code count} are of one packet, so no client has applied only the first. */
    private boolean withinPacket(long count) {
        return ticks != null && count > queueHead && (ticks[(int) (count - 1L) & queueMask] & MORE) != 0;
    }

    double updateX(long u) {
        return targetX[(int) u & queueMask];
    }

    double updateY(long u) {
        return clientTargetY((int) u & queueMask);
    }

    double updateZ(long u) {
        return targetZ[(int) u & queueMask];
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

    /** Doubles the queue; every retained update moves to its slot under the new mask. */
    private void growQueue() {
        int capacity = kinds.length * 2;
        int mask = capacity - 1;
        byte[] k = new byte[capacity];
        double[] x = new double[capacity];
        double[] y = new double[capacity];
        double[] z = new double[capacity];
        long[] q = new long[capacity];
        byte[] t = ticks == null ? null : new byte[capacity];
        for (long u = queueHead; u < queueTail; u++) {
            int from = (int) u & queueMask;
            int to = (int) u & mask;
            if (t != null) {
                t[to] = ticks[from];
            }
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
        ticks = t;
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
        /** Per merge group: the radius covering all its members ({@link #compact}). */
        final double[] groupR = new double[MAX_BRANCHES];
        final int[] tail = new int[MAX_BRANCHES];
        /** Per successor: the next one of its merge group (made later), or -1. */
        final int[] link = new int[MAX_BRANCHES];
        int count;
        int groups;
        /** For a 26.3+ viewer's entities, made with the first. */
        private QueueRows.Scratch steps;

        QueueRows.Scratch steps() {
            if (steps == null) {
                steps = new QueueRows.Scratch();
            }
            return steps;
        }

        double clock(int b) {
            return state[b * STRIDE + CLOCK];
        }

        /** Branch {@code b}: applied updates, the ball it shows ({@code shown} from {@code at}), target, skip clock. */
        void set(int b, long applied, double[] shown, int at, double tx, double ty, double tz, double clock) {
            int o = b * STRIDE;
            key[b] = applied << INC_BITS;
            state[o + X] = shown[at];
            state[o + Y] = shown[at + 1];
            state[o + Z] = shown[at + 2];
            state[o + TX] = tx;
            state[o + TY] = ty;
            state[o + TZ] = tz;
            state[o + R] = shown[at + 3];
            state[o + CLOCK] = clock;
        }

        long applied(int b) {
            return key[b] >> INC_BITS;
        }

        /** Branch {@code b} also stands for another ball and skip clock. */
        void include(int b, double[] shown, int at, double clock) {
            int o = b * STRIDE;
            double dx = shown[at] - state[o + X];
            double dy = shown[at + 1] - state[o + Y];
            double dz = shown[at + 2] - state[o + Z];
            enclose(state, o, shown[at], shown[at + 1], shown[at + 2], shown[at + 3],
                    Math.sqrt(dx * dx + dy * dy + dz * dz));
            state[o + CLOCK] = Math.min(state[o + CLOCK], clock);
        }

        /** Branch {@code b} also stands for branch {@code other}. */
        void include(int b, int other) {
            int o = other * STRIDE;
            double x = state[o + X] - state[b * STRIDE + X];
            double y = state[o + Y] - state[b * STRIDE + Y];
            double z = state[o + Z] - state[b * STRIDE + Z];
            enclose(state, b * STRIDE, state[o + X], state[o + Y], state[o + Z], state[o + R],
                    Math.sqrt(x * x + y * y + z * z));
            state[b * STRIDE + CLOCK] = Math.min(state[b * STRIDE + CLOCK], state[o + CLOCK]);
        }

        void move(int from, int to) {
            System.arraycopy(state, from * STRIDE, state, to * STRIDE, STRIDE);
            key[to] = key[from];
        }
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
            minApplied = Math.min(minApplied, key[b] >> INC_BITS);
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
                for (int i = steps == null ? -1 : steps.stepCount(b) - 1; i >= 0; i--) {
                    // A 26.3 client walks to these first.
                    spread = Math.max(spread, Math.sqrt(squared(steps.stepEnd(b, i, 0) - cx,
                            steps.stepEnd(b, i, 1) - cy, steps.stepEnd(b, i, 2) - cz)));
                }
            }
        }
        // Points each level of detail needs: updates (endpoints), and per move from a known start its samples.
        int updates = (int) (end - start);
        int moves = 0;
        for (long i = start; i < end; i++) {
            if (moves(kinds[(int) i & queueMask]) && (branches || i > start)) {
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
        // branches' centre, each sample grown by how far a branch can be from it. Where a rotation-only packet stops
        // the entity ({@link UpdateRules#rotationOnly}), it may stand anywhere on the path towards the last target, so
        // the next path's samples are grown by how far that path lies from it.
        boolean stops = rules.rotationOnly == Protocols.ROTATION_STOPS;
        double reach = 0.0D;
        double carry = 0.0D;
        double lx = branches ? cx : Double.NaN;
        double ly = cy;
        double lz = cz;
        for (long i = start; i < end; i++) {
            int slot = (int) i & queueMask;
            byte kind = kinds[slot];
            if (stops && kind == KIND_ROTATION) {
                carry = reach;
                continue;
            }
            double x = targetX[slot];
            double y = clientTargetY(slot);
            double z = targetZ[slot];
            if (lx == lx) {
                double length = Math.sqrt((x - lx) * (x - lx) + (y - ly) * (y - ly) + (z - lz) * (z - lz));
                reach = length + spread + carry;
                if (moves(kind)) {
                    for (int k = 1; k <= samples; k++) {
                        // Two samples: at a quarter and three quarters, each covering a quarter of the segment either
                        // way. One: the middle, covering half of it either way. Together every point from one end to
                        // the other.
                        double t = samples == 2 ? (2 * k - 1) / 4.0D : 0.5D;
                        int o = offset + 4 * n++;
                        out[o] = lx + (x - lx) * t;
                        out[o + 1] = ly + (y - ly) * t;
                        out[o + 2] = lz + (z - lz) * t;
                        out[o + 3] = length / (2.0D * samples) + spread + carry;
                    }
                }
            }
            int o = offset + 4 * n++;
            out[o] = x;
            out[o + 1] = y;
            out[o + 2] = z;
            out[o + 3] = slotRadius(slot);
            lx = x;
            ly = y;
            lz = z;
            spread = 0.0D;
            carry = 0.0D;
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
            double x = targetX[slot];
            double y = clientTargetY(slot);
            double z = targetZ[slot];
            double r = slotRadius(slot);
            minX = Math.min(minX, x - r);
            minY = Math.min(minY, y - r);
            minZ = Math.min(minZ, z - r);
            maxX = Math.max(maxX, x + r);
            maxY = Math.max(maxY, y + r);
            maxZ = Math.max(maxZ, z + r);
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

    /** Whether a modern server told this player's pose or scale: {@link #halfWidth} and {@link #height} are of those. */
    public boolean sized() {
        return followsPose && lowHeight != 0.0D;
    }

    /** Whether the client may still show an earlier pose or scale: the box is the larger of them. */
    public boolean sizeChanging() {
        return sizeSeq >= 0L;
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
                    for (int i = steps == null ? -1 : steps.stepCount(b) - 1; i >= 0; i--) {
                        minX = Math.min(minX, steps.stepEnd(b, i, 0));
                        minY = Math.min(minY, steps.stepEnd(b, i, 1));
                        minZ = Math.min(minZ, steps.stepEnd(b, i, 2));
                        maxX = Math.max(maxX, steps.stepEnd(b, i, 0));
                        maxY = Math.max(maxY, steps.stepEnd(b, i, 1));
                        maxZ = Math.max(maxZ, steps.stepEnd(b, i, 2));
                    }
                }
            }
        }
        if (queued) {
            for (long u = queueHead; u < queueTail; u++) {
                int slot = (int) u & queueMask;
                double x = targetX[slot];
                double y = clientTargetY(slot);
                double z = targetZ[slot];
                double r = slotRadius(slot);
                minX = Math.min(minX, x - r);
                minY = Math.min(minY, y - r);
                minZ = Math.min(minZ, z - r);
                maxX = Math.max(maxX, x + r);
                maxY = Math.max(maxY, y + r);
                maxZ = Math.max(maxZ, z + r);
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
        return (int) (queueTail - queueHead);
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
