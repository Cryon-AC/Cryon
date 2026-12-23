package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What only a modern server tells its client about itself and an attack depends on: how far it reaches, its scale and
 * its pose, as far as the client's release has them. Null in {@code PlayerContext} on a 1.8.8 server, where none of it
 * exists. Network thread.
 */
public final class ModernSelf {

    /** {@code Attributes.ENTITY_INTERACTION_RANGE} without modifiers. */
    public static final double DEFAULT_ENTITY_RANGE = 3.0D;
    /** {@code Attributes.BLOCK_INTERACTION_RANGE} without modifiers. */
    public static final double DEFAULT_BLOCK_RANGE = 4.5D;
    /** Own pings after a glide starts in which the server's pose for it arrives (one is sent each server tick). */
    private static final int GLIDE_ANSWER = 5;

    private final SyncedValue entityRange = new SyncedValue(DEFAULT_ENTITY_RANGE);
    private final SyncedValue blockRange = new SyncedValue(DEFAULT_BLOCK_RANGE);
    private final SyncedValue scale = new SyncedValue(1.0D);
    /** 1 for a pose with the low eye (gliding, swimming, crawling, a riptide spin), else 0. */
    private final SyncedValue lowPose = new SyncedValue(0.0D);
    private int pose;
    /** {@link Protocols#hasRangeAndScale}: else it hits up to 3 blocks away, in creative 6, and has no scale. */
    private boolean ranged = true;
    private boolean swims = true;
    private boolean boxFollowsPose = true;
    /** Own pings sent when the client last started to glide. */
    private long glideSeq = Long.MIN_VALUE;

    /** The client's release: told before anything else of it is. */
    public void setVersion(int protocol) {
        ranged = Protocols.hasRangeAndScale(protocol);
        swims = Protocols.swims(protocol);
        boxFollowsPose = Protocols.boxFollowsPose(protocol);
    }

    /** Whether the server decides how far the client reaches ({@link #entityRange}). */
    public boolean ranged() {
        return ranged;
    }

    /** Returns false for an attribute that is none of these, or that the client does not get. */
    public boolean onAttribute(int attribute, double value, long seqBefore) {
        if (!ranged) {
            return false;
        }
        if (attribute == ConnectionEvents.ATTRIBUTE_ENTITY_RANGE) {
            entityRange.set(value, seqBefore);
        } else if (attribute == ConnectionEvents.ATTRIBUTE_BLOCK_RANGE) {
            blockRange.set(value, seqBefore);
        } else if (attribute == ConnectionEvents.ATTRIBUTE_SCALE) {
            scale.set(value, seqBefore);
        } else {
            return false;
        }
        return true;
    }

    /**
     * The server's pose for the client itself. The client works out its own, which the server follows with its packets:
     * an elytra start is seen at once ({@link #onGlide}); a crawl under a block that was just placed shows here up to a
     * round trip late. A client before 1.14 keeps the low box and eye of a glide or a swim until it has room to stand,
     * one before 1.13 neither swims nor spins.
     */
    public void onPose(int pose, long seqBefore) {
        this.pose = pose;
        boolean low = pose == ConnectionEvents.POSE_FALL_FLYING
                || swims && (pose == ConnectionEvents.POSE_SWIMMING || pose == ConnectionEvents.POSE_SPIN_ATTACK)
                || !boxFollowsPose && pose != ConnectionEvents.POSE_STANDING && lowPose.latest() > 0.0D;
        lowPose.set(low ? 1.0D : 0.0D, seqBefore);
    }

    /** The client started to glide ({@link ConnectionEvents#ACTION_START_GLIDING}): it is in that pose from now on. */
    public void onGlide(long sentSeq) {
        glideSeq = sentSeq;
    }

    public void onAcked(long ackedSeq) {
        entityRange.onAcked(ackedSeq);
        blockRange.onAcked(ackedSeq);
        if (boxFollowsPose) {
            lowPose.onAcked(ackedSeq);
        }
    }

    /**
     * The client's tick ended: a scale it had processed is in its box and eye height from now on, not before
     * ({@code LivingEntity.tick}: {@code refreshDirtyAttributes}, after the tick's attacks), and before 1.14 so is the
     * pose ({@code EntityPlayer.updateSize}).
     */
    public void endTick(long ackedSeq) {
        scale.onAcked(ackedSeq);
        if (!boxFollowsPose) {
            lowPose.onAcked(ackedSeq);
        }
    }

    /**
     * The client has a new player entity: it has the eye height of scale 1 until its own first tick ends, also with the
     * old one's attributes ({@code handleRespawn}: they are given to it after its dimensions).
     */
    public void newPlayer() {
        scale.restart(1.0D);
    }

    /** The farthest it may reach, having processed what was written before transaction {@code processedSeq} (or -1). */
    public double entityRange(long processedSeq) {
        return entityRange.high(processedSeq);
    }

    /** The farthest it may click a block. */
    public double blockRange() {
        return blockRange.high();
    }

    /** Whether its eye may be at the height of the low poses. */
    public boolean lowPosePossible(long sentSeq) {
        return lowPose.high() > 0.0D || glideSeq != Long.MIN_VALUE && sentSeq - glideSeq <= GLIDE_ANSWER;
    }

    /**
     * What its eye height is multiplied by, or NaN while that is not sure: a new scale on its way, or a low pose.
     */
    public double eyeScale(long sentSeq) {
        return lowPosePossible(sentSeq) || scale.latest() != scale.applied() ? Double.NaN : scale.applied();
    }

    public SyncedValue scale() {
        return scale;
    }

    /** Writes the state at the start of a trace or replay segment. */
    public void write(ConnectionEvents out, long nanos, int selfId) {
        write(out, nanos, selfId, ConnectionEvents.ATTRIBUTE_ENTITY_RANGE, entityRange, DEFAULT_ENTITY_RANGE);
        write(out, nanos, selfId, ConnectionEvents.ATTRIBUTE_BLOCK_RANGE, blockRange, DEFAULT_BLOCK_RANGE);
        write(out, nanos, selfId, ConnectionEvents.ATTRIBUTE_SCALE, scale, 1.0D);
        if (pose != ConnectionEvents.POSE_STANDING) {
            out.serverEntityPose(nanos, selfId, pose);
        }
    }

    private static void write(ConnectionEvents out, long nanos, int selfId, int attribute, SyncedValue value,
                              double initial) {
        if (value.applied() != initial) {
            out.serverEntityAttribute(nanos, selfId, attribute, value.applied());
        }
        if (value.latest() != value.applied()) {
            out.serverEntityAttribute(nanos, selfId, attribute, value.latest());
        }
    }
}
