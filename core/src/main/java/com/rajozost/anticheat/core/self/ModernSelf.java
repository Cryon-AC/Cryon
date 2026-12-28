package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.SyncedValue;

/**
 * What only a modern server tells its client about itself and an attack depends on: how far it reaches, its scale and
 * its pose. Null in {@code PlayerContext} on a 1.8.8 server, where none of it exists. Network thread.
 */
public final class ModernSelf {

    /** {@code Attributes.ENTITY_INTERACTION_RANGE} without modifiers. */
    public static final double DEFAULT_ENTITY_RANGE = 3.0D;
    /** {@code Attributes.BLOCK_INTERACTION_RANGE} without modifiers. */
    public static final double DEFAULT_BLOCK_RANGE = 4.5D;
    /** {@code Attributes.STEP_HEIGHT} of a player without modifiers. */
    public static final double DEFAULT_STEP_HEIGHT = 0.6D;
    /** Own pings after a glide starts in which the server's pose for it arrives (one is sent each server tick). */
    private static final int GLIDE_ANSWER = 5;

    private final SyncedValue entityRange = new SyncedValue(DEFAULT_ENTITY_RANGE);
    private final SyncedValue blockRange = new SyncedValue(DEFAULT_BLOCK_RANGE);
    private final SyncedValue scale = new SyncedValue(1.0D);
    private final SyncedValue stepHeight = new SyncedValue(DEFAULT_STEP_HEIGHT);
    /** 1 for a pose with the low eye (gliding, swimming, crawling, a riptide spin), else 0. */
    private final SyncedValue lowPose = new SyncedValue(0.0D);
    /** 1 for the pose of a sleeper or a dead player, whose box is a fifth of a block on every side, else 0. */
    private final SyncedValue tiny = new SyncedValue(0.0D);
    /** The server's pose, applied when the client's tick ends: what is pending came to it since, or not yet. */
    private final SyncedValue told = new SyncedValue(ConnectionEvents.POSE_STANDING);
    private int pose;
    /** Own pings sent when the client last started to glide. */
    private long glideSeq = Long.MIN_VALUE;

    /** Returns false for an attribute that is none of these. */
    public boolean onAttribute(int attribute, double value, long seqBefore) {
        if (attribute == ConnectionEvents.ATTRIBUTE_ENTITY_RANGE) {
            entityRange.set(value, seqBefore);
        } else if (attribute == ConnectionEvents.ATTRIBUTE_BLOCK_RANGE) {
            blockRange.set(value, seqBefore);
        } else if (attribute == ConnectionEvents.ATTRIBUTE_SCALE) {
            scale.set(value, seqBefore);
        } else if (attribute == ConnectionEvents.ATTRIBUTE_STEP_HEIGHT) {
            stepHeight.set(value, seqBefore);
        } else {
            return false;
        }
        return true;
    }

    /**
     * The server's pose for the client itself. The client works out its own, which the server follows with its packets:
     * an elytra start is seen at once ({@link #onGlide}); a crawl under a block that was just placed shows here up to a
     * round trip late.
     */
    public void onPose(int pose, long seqBefore) {
        this.pose = pose;
        told.set(pose, seqBefore);
        boolean low = pose == ConnectionEvents.POSE_FALL_FLYING || pose == ConnectionEvents.POSE_SWIMMING
                || pose == ConnectionEvents.POSE_SPIN_ATTACK;
        lowPose.set(low ? 1.0D : 0.0D, seqBefore);
        tiny.set(pose == ConnectionEvents.POSE_SLEEPING || pose == ConnectionEvents.POSE_DYING ? 1.0D : 0.0D, seqBefore);
    }

    /** The client gets a new player entity, which stands. */
    public void onRespawn(long seqBefore) {
        if (pose != ConnectionEvents.POSE_STANDING) {
            onPose(ConnectionEvents.POSE_STANDING, seqBefore);
        }
    }

    /** The client started to glide ({@link ConnectionEvents#ACTION_START_GLIDING}): it is in that pose from now on. */
    public void onGlide(long sentSeq) {
        glideSeq = sentSeq;
    }

    public void onAcked(long ackedSeq) {
        entityRange.onAcked(ackedSeq);
        blockRange.onAcked(ackedSeq);
        lowPose.onAcked(ackedSeq);
        tiny.onAcked(ackedSeq);
        stepHeight.onAcked(ackedSeq);
    }

    /**
     * The client's tick ended: a scale it had processed is in its box and eye height from now on, not before
     * ({@code LivingEntity.tick}: {@code refreshDirtyAttributes}, after the tick's attacks), and it has worked out its
     * own pose again.
     */
    public void endTick(long ackedSeq) {
        scale.onAcked(ackedSeq);
        told.onAcked(ackedSeq);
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
     * Whether the server's word may have given it the other upright pose than its shift key says ({@code sneaking}): the
     * pose the server has for it is its own until its next tick ends ({@code Entity.onSyncedDataUpdated}), and comes a
     * round trip after the keys.
     */
    public boolean otherPoseCame(boolean sneaking, long ackedSeq) {
        return told.came(sneaking ? ConnectionEvents.POSE_STANDING : ConnectionEvents.POSE_CROUCHING, ackedSeq);
    }

    /**
     * As {@link #otherPoseCame}, or it may crouch without the key where there is no room to stand ({@code
     * Player.updatePlayerPose}), as the server's player does. For who does not look at the blocks around it.
     */
    public boolean otherEyePossible(boolean sneaking, long ackedSeq) {
        return otherPoseCame(sneaking, ackedSeq) || !sneaking && told.applied() == ConnectionEvents.POSE_CROUCHING;
    }

    /** Whether it may lie in a bed or be dead, and passes where nobody else does. */
    public boolean tinyPossible() {
        return tiny.high() > 0.0D;
    }

    /**
     * What the eye height of its keys is multiplied by, or NaN while that is not sure: a new scale on its way, or
     * another pose.
     */
    public double eyeScale(boolean sneaking, LatencyTracker latency) {
        return lowPosePossible(latency.sentSequence()) || otherEyePossible(sneaking, latency.ackedSequence())
                || !scale.sure() ? Double.NaN : scale.applied();
    }

    public SyncedValue scale() {
        return scale;
    }

    /** How high it steps up a block's side ({@code LivingEntity.maxUpStep}). */
    public SyncedValue stepHeight() {
        return stepHeight;
    }

    /** Writes the state at the start of a trace or replay segment. */
    public void write(ConnectionEvents out, long nanos, int selfId) {
        write(out, nanos, selfId, ConnectionEvents.ATTRIBUTE_ENTITY_RANGE, entityRange, DEFAULT_ENTITY_RANGE);
        write(out, nanos, selfId, ConnectionEvents.ATTRIBUTE_BLOCK_RANGE, blockRange, DEFAULT_BLOCK_RANGE);
        write(out, nanos, selfId, ConnectionEvents.ATTRIBUTE_SCALE, scale, 1.0D);
        write(out, nanos, selfId, ConnectionEvents.ATTRIBUTE_STEP_HEIGHT, stepHeight, DEFAULT_STEP_HEIGHT);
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
