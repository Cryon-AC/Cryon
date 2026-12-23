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
    /** {@code Attributes.SNEAKING_SPEED} without modifiers. */
    public static final double DEFAULT_SNEAKING_SPEED = 0.3D;
    /** {@code Attributes.GRAVITY} without modifiers. */
    public static final double DEFAULT_GRAVITY = 0.08D;
    /** {@code Attributes.JUMP_STRENGTH} without modifiers: 0.42F. */
    public static final double DEFAULT_JUMP_STRENGTH = 0.41999998688697815D;
    /** What one level of Depth Strider adds to {@code water_movement_efficiency} (a float). */
    private static final float STRIDER_LEVEL = 0.33333334F;
    /** Own pings after a glide starts in which the server's pose for it arrives (one is sent each server tick). */
    private static final int GLIDE_ANSWER = 5;

    private final SyncedValue entityRange = new SyncedValue(DEFAULT_ENTITY_RANGE);
    private final SyncedValue blockRange = new SyncedValue(DEFAULT_BLOCK_RANGE);
    private final SyncedValue scale = new SyncedValue(1.0D);
    private final SyncedValue stepHeight = new SyncedValue(DEFAULT_STEP_HEIGHT);
    private final SyncedValue sneakingSpeed = new SyncedValue(DEFAULT_SNEAKING_SPEED);
    private final SyncedValue waterEfficiency = new SyncedValue(0.0D);
    private final SyncedValue movementEfficiency = new SyncedValue(0.0D);
    private final SyncedValue gravity = new SyncedValue(DEFAULT_GRAVITY);
    private final SyncedValue jumpStrength = new SyncedValue(DEFAULT_JUMP_STRENGTH);
    private final double[] levels = new double[SyncedValue.MAX_VALUES];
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
        SyncedValue v = value(attribute);
        if (v == null) {
            return false;
        }
        v.set(value, seqBefore);
        return true;
    }

    /** By {@code ConnectionEvents.ATTRIBUTE_}; null for one that is not kept. */
    private SyncedValue value(int attribute) {
        switch (attribute) {
            case ConnectionEvents.ATTRIBUTE_ENTITY_RANGE:
                return entityRange;
            case ConnectionEvents.ATTRIBUTE_BLOCK_RANGE:
                return blockRange;
            case ConnectionEvents.ATTRIBUTE_SCALE:
                return scale;
            case ConnectionEvents.ATTRIBUTE_STEP_HEIGHT:
                return stepHeight;
            case ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED:
                return sneakingSpeed;
            case ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY:
                return waterEfficiency;
            case ConnectionEvents.ATTRIBUTE_MOVEMENT_EFFICIENCY:
                return movementEfficiency;
            case ConnectionEvents.ATTRIBUTE_GRAVITY:
                return gravity;
            case ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH:
                return jumpStrength;
            default:
                return null;
        }
    }

    /** The value of an {@code ATTRIBUTE_} without modifiers. */
    public static double plain(int attribute) {
        switch (attribute) {
            case ConnectionEvents.ATTRIBUTE_ENTITY_RANGE:
                return DEFAULT_ENTITY_RANGE;
            case ConnectionEvents.ATTRIBUTE_BLOCK_RANGE:
                return DEFAULT_BLOCK_RANGE;
            case ConnectionEvents.ATTRIBUTE_SCALE:
                return 1.0D;
            case ConnectionEvents.ATTRIBUTE_STEP_HEIGHT:
                return DEFAULT_STEP_HEIGHT;
            case ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED:
                return DEFAULT_SNEAKING_SPEED;
            case ConnectionEvents.ATTRIBUTE_GRAVITY:
                return DEFAULT_GRAVITY;
            case ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH:
                return DEFAULT_JUMP_STRENGTH;
            default:
                return 0.0D;
        }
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
        sneakingSpeed.onAcked(ackedSeq);
        waterEfficiency.onAcked(ackedSeq);
        movementEfficiency.onAcked(ackedSeq);
        gravity.onAcked(ackedSeq);
        jumpStrength.onAcked(ackedSeq);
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
        return lowPose.high() > 0.0D || glideAsked(sentSeq);
    }

    /** Whether the client started to glide itself, and the server's answer may still be on its way. */
    public boolean glideAsked(long sentSeq) {
        return glideSeq != Long.MIN_VALUE && sentSeq - glideSeq <= GLIDE_ANSWER;
    }

    /**
     * Whether its eye may be that of the other upright pose than its shift key says ({@code sneaking}). The server's
     * pose for it is its own until its next tick ends ({@code Entity.onSyncedDataUpdated}), and comes a round trip after
     * the keys. And without the key it crouches where there is no room to stand ({@code Player.updatePlayerPose}): so
     * does the server's player.
     */
    public boolean otherEyePossible(boolean sneaking, long ackedSeq) {
        return sneaking ? told.came(ConnectionEvents.POSE_STANDING, ackedSeq)
                : told.applied() == ConnectionEvents.POSE_CROUCHING || told.came(ConnectionEvents.POSE_CROUCHING, ackedSeq);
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
                || scale.latest() != scale.applied() ? Double.NaN : scale.applied();
    }

    public SyncedValue scale() {
        return scale;
    }

    /**
     * Whether it certainly moves with the attributes {@code PlayerPhysics} knows: scale, step height, gravity and jump
     * strength without modifiers, and none of the others in between two values.
     */
    public boolean movesPlainly() {
        return only(scale, 1.0D) && only(stepHeight, DEFAULT_STEP_HEIGHT) && only(gravity, DEFAULT_GRAVITY)
                && only(jumpStrength, DEFAULT_JUMP_STRENGTH) && only(sneakingSpeed, sneakingSpeed.applied())
                && only(movementEfficiency, movementEfficiency.applied());
    }

    private static boolean only(SyncedValue v, double value) {
        return v.low() == value && v.high() == value;
    }

    /** What a sneak leaves of the keys ({@code LocalPlayer.modifyInput}), as long as {@link #movesPlainly}. */
    public float sneakingSpeed() {
        return (float) sneakingSpeed.applied();
    }

    /** {@code LivingEntity.getBlockSpeedFactor}, as long as {@link #movesPlainly}. */
    public float movementEfficiency() {
        return (float) movementEfficiency.applied();
    }

    /**
     * The levels of Depth Strider its water efficiency may be of, one bit each; 0 if it may be one that no level
     * gives.
     */
    public int striders() {
        int mask = 0;
        for (int i = waterEfficiency.values(levels) - 1; i >= 0; i--) {
            int level = strider((float) levels[i]);
            if (level < 0) {
                return 0;
            }
            mask |= 1 << level;
        }
        return mask;
    }

    private static int strider(float efficiency) {
        for (int level = 0; level <= 3; level++) {
            if (Math.abs(efficiency - level * STRIDER_LEVEL) < 1.0E-6F) {
                return level;
            }
        }
        return -1;
    }

    /** How high it steps up a block's side ({@code LivingEntity.maxUpStep}). */
    public SyncedValue stepHeight() {
        return stepHeight;
    }

    /** Writes the state at the start of a trace or replay segment. */
    public void write(ConnectionEvents out, long nanos, int selfId) {
        for (int attribute = 0; attribute < ConnectionEvents.ATTRIBUTES; attribute++) {
            SyncedValue value = value(attribute);
            if (value != null) {
                write(out, nanos, selfId, attribute, value, plain(attribute));
            }
        }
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
