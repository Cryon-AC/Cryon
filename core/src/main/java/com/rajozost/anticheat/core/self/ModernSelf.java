package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What only a modern server tells its client about itself: the attributes an attack or a move depends on, among them how
 * far it reaches and its scale, and its pose. Null in {@code PlayerContext} on a 1.8.8 server, where none of it exists.
 * Network thread.
 */
public final class ModernSelf {

    /** A player's attributes without modifiers ({@code Attributes}), by {@code ConnectionEvents.ATTRIBUTE_}. */
    private static final double[] PLAIN = new double[ConnectionEvents.ATTRIBUTES];

    static {
        PLAIN[ConnectionEvents.ATTRIBUTE_ENTITY_RANGE] = 3.0D;
        PLAIN[ConnectionEvents.ATTRIBUTE_SCALE] = 1.0D;
        PLAIN[ConnectionEvents.ATTRIBUTE_BLOCK_RANGE] = 4.5D;
        PLAIN[ConnectionEvents.ATTRIBUTE_STEP_HEIGHT] = 0.6D;
        PLAIN[ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED] = 0.3D;
        PLAIN[ConnectionEvents.ATTRIBUTE_GRAVITY] = 0.08D;
        PLAIN[ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH] = 0.42F;
        PLAIN[ConnectionEvents.ATTRIBUTE_AIR_DRAG] = 1.0D;
        PLAIN[ConnectionEvents.ATTRIBUTE_FRICTION] = 1.0D;
        PLAIN[ConnectionEvents.ATTRIBUTE_ATTACK_SPEED] = 4.0D;
        PLAIN[ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED] = 1.0D;
        PLAIN[ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED] = 0.2D;
    }

    private final SyncedValue[] attributes = new SyncedValue[ConnectionEvents.ATTRIBUTES];
    private final SyncedValue scale;
    /** 1 for a pose with the low eye (gliding, swimming, crawling, a riptide spin), else 0. */
    private final SyncedValue lowPose = new SyncedValue(0.0D);
    /** 1 for the pose of a sleeper or a dead player, whose box is a fifth of a block on every side, else 0. */
    private final SyncedValue tiny = new SyncedValue(0.0D);
    /** The server's pose, applied when the client's tick ends: what is pending came to it since, or not yet. */
    private final SyncedValue told = new SyncedValue(ConnectionEvents.POSE_STANDING);
    private int pose;
    /** What carries its glide. */
    public final Rockets rockets = new Rockets();
    /** The client began to glide since its last tick ended. */
    private boolean startedGlide;
    /** Own pings sent before the first and the last pull of a fishing rod that may yet be in a tick; -1 none. */
    private long pullFrom = -1L;
    private long pullTo;
    /** The last of the server's flags and use, for a trace that starts here. */
    private int flags;
    private int use;
    /** What the server says that the client's player does. */
    public final SelfWord word = new SelfWord();
    /** How much of the keys is left while it uses its item. */
    private float usePace = OwnTraits.PLAIN.usePace;
    /**
     * 1 while the client glides, else 0: from its own start on, until the server's flags say otherwise; it never ends a
     * glide itself, not even on the ground. Applied when its tick ends, where it works out its pose.
     */
    private final SyncedValue glide = new SyncedValue(0.0D);

    public ModernSelf() {
        for (int i = 0; i < attributes.length; i++) {
            attributes[i] = new SyncedValue(PLAIN[i]);
        }
        scale = attributes[ConnectionEvents.ATTRIBUTE_SCALE];
    }

    /** The value of an {@code ATTRIBUTE_} without modifiers. */
    public static double plain(int attribute) {
        return PLAIN[attribute];
    }

    /** Returns false for an attribute that is none of these. */
    public boolean onAttribute(int attribute, double value, long seqBefore) {
        if (attribute < 0 || attribute >= attributes.length) {
            return false;
        }
        attributes[attribute].set(value, seqBefore);
        return true;
    }

    /** What it has of an {@code ATTRIBUTE_}, after its modifiers. */
    public SyncedValue attribute(int attribute) {
        return attributes[attribute];
    }

    /**
     * The server's pose for the client itself. The client works out its own, which the server follows with its packets:
     * an elytra start is seen at once ({@link #onGlide}); a crawl under a block that was just placed shows here up to a
     * round trip late.
     */
    public void onPose(int pose, long seqBefore) {
        this.pose = pose;
        word.onPose(pose, seqBefore);
        told.set(pose, seqBefore);
        boolean low = pose == ConnectionEvents.POSE_FALL_FLYING || pose == ConnectionEvents.POSE_SWIMMING
                || pose == ConnectionEvents.POSE_SPIN_ATTACK;
        lowPose.set(low ? 1.0D : 0.0D, seqBefore);
        tiny.set(pose == ConnectionEvents.POSE_SLEEPING || pose == ConnectionEvents.POSE_DYING ? 1.0D : 0.0D, seqBefore);
    }

    /** The client gets a new player entity, which stands. {@code keepsData}: it glides and spins as the old one did. */
    public void onRespawn(boolean keepsData, long seqBefore) {
        rockets.allWent(seqBefore);
        if (!keepsData) {
            onFlags(0, seqBefore);
            onUse(0, seqBefore);
        }
        if (pose != ConnectionEvents.POSE_STANDING) {
            onPose(ConnectionEvents.POSE_STANDING, seqBefore);
        }
    }

    /**
     * It uses an item: the {@code USE_*} it is but for {@link ConnectionEvents#USE_PACE}, which only a client of a
     * release that has it goes by.
     */
    public int uses(int kind, int protocol) {
        boolean own = kind >= ConnectionEvents.USE_PACE;
        usePace = own && protocol >= Protocols.V1_21_11 ? (kind - ConnectionEvents.USE_PACE) / 100.0F : OwnTraits.PLAIN.usePace;
        return own ? ConnectionEvents.USE_UNCLEAR : kind;
    }

    public float usePace() {
        return usePace;
    }

    /**
     * The client started to glide ({@link ConnectionEvents#ACTION_START_GLIDING}): it is in that pose from now on,
     * whatever flags it had before it. Not up to 1.14.4, where it only asks and glides once the server says so.
     */
    public void onGlide(long ackedSeq) {
        glide.own(1.0D, ackedSeq);
        startedGlide = true;
    }

    /** The client began to glide in the tick that ends now. */
    public boolean startedGlide() {
        return startedGlide;
    }

    /** Behind the tick's listeners. */
    public void nextTick(long ackedSeq) {
        startedGlide = false;
        pullFrom = ackedSeq > pullTo ? -1L : pullFrom;
    }

    /** {@link ConnectionEvents#serverRodPull}. */
    public void onRodPull(long seqBefore) {
        pullFrom = pullFrom < 0L ? seqBefore : pullFrom;
        pullTo = seqBefore;
    }

    /** A fishing rod may have pulled it in the tick that ends now, by how much only the client knows. */
    public boolean pulled(long ackedSeq) {
        return pullFrom >= 0L && ackedSeq >= pullFrom;
    }

    /** The client got a rocket that carries it, or lost the entity {@code id}. */
    public void onRocket(int id, long seqBefore) {
        rockets.came(id, seqBefore);
    }

    public void onDestroy(int id, long seqBefore) {
        rockets.went(id, seqBefore);
    }

    /** {@link ConnectionEvents#serverSelfFlags}. */
    public void onFlags(int flags, long seqBefore) {
        this.flags = flags;
        word.onFlags(flags, seqBefore);
        double glides = (flags & ConnectionEvents.FLAG_GLIDING) != 0 ? 1.0D : 0.0D;
        if (glides != glide.latest()) {
            glide.set(glides, seqBefore);
        }
    }

    /** {@link ConnectionEvents#serverSelfUse}. */
    public void onUse(int flags, long seqBefore) {
        use = flags;
        word.onUse(flags, seqBefore);
    }

    public void onAcked(long ackedSeq) {
        for (SyncedValue attribute : attributes) {
            if (attribute != scale) {
                attribute.onAcked(ackedSeq);
            }
        }
        lowPose.onAcked(ackedSeq);
        tiny.onAcked(ackedSeq);
    }

    /**
     * The client's tick ended: a scale it had processed is in its box and eye height from now on, not before
     * ({@code LivingEntity.tick}: {@code refreshDirtyAttributes}, after the tick's attacks), and it has worked out its
     * own pose again.
     */
    public void endTick(long ackedSeq) {
        scale.onAcked(ackedSeq);
        told.onAcked(ackedSeq);
        glide.onAcked(ackedSeq);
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
        return attributes[ConnectionEvents.ATTRIBUTE_ENTITY_RANGE].high(processedSeq);
    }

    /** The farthest it may click a block. */
    public double blockRange() {
        return attributes[ConnectionEvents.ATTRIBUTE_BLOCK_RANGE].high();
    }

    /** How high its eye is above its feet while it surely glides, or NaN. */
    public double glidingEye() {
        return glide.low() > 0.0D && scale.sure() ? (double) 0.4F * scale.applied() : Double.NaN;
    }

    /** Whether its eye may be at the height of the low poses. */
    public boolean lowPosePossible() {
        return lowPose.high() > 0.0D || glide.high() > 0.0D;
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
        return lowPosePossible() || otherEyePossible(sneaking, latency.ackedSequence())
                || !scale.sure() ? Double.NaN : scale.applied();
    }

    public SyncedValue scale() {
        return scale;
    }

    /** How high it steps up a block's side ({@code LivingEntity.maxUpStep}). */
    public SyncedValue stepHeight() {
        return attributes[ConnectionEvents.ATTRIBUTE_STEP_HEIGHT];
    }

    /** Writes the state at the start of a trace or replay segment. */
    public void write(ConnectionEvents out, long nanos, int selfId) {
        for (int i = 0; i < attributes.length; i++) {
            write(out, nanos, selfId, i, attributes[i], PLAIN[i]);
        }
        if (pose != ConnectionEvents.POSE_STANDING) {
            out.serverEntityPose(nanos, selfId, pose);
        }
        if (flags != 0) {
            out.serverSelfFlags(nanos, flags);
        }
        if (use != 0) {
            out.serverSelfUse(nanos, use);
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
