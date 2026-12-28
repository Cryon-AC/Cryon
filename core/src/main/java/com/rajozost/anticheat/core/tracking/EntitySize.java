package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * The box of one tracked entity as the viewer's client builds it: its type's, or a player's by the sneak flag (a 1.8
 * server) or by the pose and scale a modern server sends. A change counts from the transaction before it on; until the
 * client has certainly processed it, the box is the larger of both ({@link #height}) and {@link #certainHeight} the
 * smaller.
 */
final class EntitySize {

    /** {@code S0F} type of a tracked mob, or -1 for a player. */
    private final int mobType;
    /** Box half width and height as the client's {@code Entity.setPosition} builds it. */
    double halfWidth;
    private double standingHeight;
    /** The height now: {@link #CROUCHING_HEIGHT} while the client certainly shows the crouching pose, else standing. */
    double height;
    /** A 1.14+ player's box in the crouching pose ({@code Player.POSES}: 0.6 by 1.5F). */
    public static final double CROUCHING_HEIGHT = (double) 1.5F;
    /** A sneaking player's box in 1.9-1.13.2 ({@code EntityPlayer.updateSize}). */
    public static final double SNEAKING_HEIGHT = (double) 1.65F;
    private static final int SNEAKING = 2;
    /** Flag byte last sent ({@link #onFlags}), the transaction before its last sneak change, and if that is acked. */
    int flags;
    private long flagsSeq;
    private boolean flagsAcked = true;
    private boolean poses;
    /** The viewer's client shrinks sneaking players (1.9-1.13.2), and whether this one was ever shown sneaking. */
    private boolean shrinks;
    private boolean sneaked;
    /** A modern server's pose and scale of this entity ({@link #onPose}, {@link #onScale}), as last sent. */
    private int shownPose;
    private float scale = 1.0F;
    /** While {@link #sizeSeq} is not negative: a pose or scale sent after that transaction may not be processed yet. */
    private long sizeSeq = -1L;
    /** The viewer's half width of this mob once its box is around its position ({@link #onUpdate}). */
    private double movedHalfWidth;
    /** The transaction before the mob's first update, or one of these. */
    private long movedSeq = UNMOVED;
    private static final long UNMOVED = -2L;
    private static final long MOVED = -1L;
    /** The client has the update after a change of size, and the next tick puts the box around the position. */
    private static final long MOVES = -3L;
    /**
     * A slime's size as last sent, else {@link MobSizes#BABY} or {@link MobSizes#GROWN}, and while not negative the
     * transaction before a change of it.
     */
    private int mobSize;
    private long mobSeq = -1L;
    /** The least height the client may show a mob with while {@link #mobSeq} is not negative. */
    private double leastHeight;
    /** The least a mob's box may reach from its position to its lowest corner, which a change of size keeps. */
    private double corner = MobSizes.SPAWN_HALF_WIDTH;
    private int protocol = Protocols.V1_8;
    /** The lowest height the client may show with those, 0 before any. */
    private double lowHeight;

    EntitySize(int mobType) {
        this.mobType = mobType;
        this.halfWidth = mobType < 0 ? Aabb.PLAYER_HALF_WIDTH : MobSizes.halfWidth(mobType);
        this.standingHeight = mobType < 0 ? Aabb.PLAYER_HEIGHT : MobSizes.height(mobType);
        this.height = standingHeight;
        this.movedHalfWidth = halfWidth;
        this.corner = halfWidth;
    }

    /**
     * An update of the entity written after transaction {@code seqBefore}. Every one makes a client before 1.11 set
     * the position again, which puts a box that grew after the spawn around it ({@link MobSizes#spawnHalfWidth}).
     */
    void onUpdate(long seqBefore) {
        if (movedSeq == UNMOVED && mobType >= 0) {
            movedSeq = Math.max(seqBefore, 0L);
        }
    }

    /**
     * A slime's size from its spawn packet. The client makes every slime equally wide, puts it at its position and then
     * gives it its size, which may keep the box's lowest corner until its first update ({@link MobSizes#slimeReach}).
     */
    void spawnSlime(int size) {
        mobSize = size;
        corner = MobSizes.slimeSpawnHalfWidth(protocol);
        double width = MobSizes.slimeWidth(size, protocol);
        movedHalfWidth = MobSizes.slimeHalfWidth(size, protocol);
        halfWidth = MobSizes.slimeReach(size, corner, protocol);
        standingHeight = width;
        height = width;
    }

    /**
     * Another size of a slime, or {@link MobSizes#BABY} or {@link MobSizes#GROWN}, written after transaction {@code
     * seqBefore}. The box keeps its lowest corner again, until an update after this packet; until the client has
     * certainly processed both, it is the largest of all. Returns how much half the width changes by.
     */
    double onMobSize(int size, long seqBefore) {
        if (size == mobSize) {
            return 0.0D;
        }
        double before = movedHalfWidth;
        leastHeight = mobSeq < 0L ? standingHeight : leastHeight;
        mobSize = size;
        mobSeq = Math.max(seqBefore, 0L);
        corner = Math.min(corner, before);
        movedHalfWidth = (double) (MobSizes.width(mobType, size, protocol) / 2.0F);
        movedSeq = UNMOVED;
        halfWidth = Math.max(halfWidth, MobSizes.resizedReach(mobType, size, corner, protocol));
        standingHeight = (double) MobSizes.height(mobType, size, protocol);
        height = Math.max(height, standingHeight);
        leastHeight = Math.min(leastHeight, standingHeight);
        return movedHalfWidth - before;
    }

    int mobSize() {
        return mobSize;
    }

    /** A mob's box is its type's in the viewer's release ({@link MobSizes}); a mob does not crouch. */
    void setVersion(int protocol) {
        boolean changed = protocol != this.protocol;
        this.protocol = protocol;
        if (changed && mobSize > 0) {
            spawnSlime(mobSize); // until its next update no box is larger
            movedSeq = UNMOVED;
        }
        if (mobType >= 0 && !MobSizes.slime(mobType)) {
            mobSize = MobSizes.GROWN; // no box is larger
            corner = MobSizes.halfWidth(mobType, protocol);
            movedHalfWidth = MobSizes.halfWidth(mobType, protocol);
            halfWidth = movedSeq == MOVED ? movedHalfWidth : MobSizes.spawnHalfWidth(mobType, protocol);
            standingHeight = MobSizes.height(mobType, protocol);
            height = standingHeight;
        }
    }

    /**
     * A client tick: the client has processed everything written before transaction {@code ackedLo}. With {@code
     * optional} it may not have run, and only a tick gives a 1.7 client's slime and a 1.8 client's animal its size.
     */
    void tick(long ackedLo, boolean optional) {
        boolean legacy = Protocols.legacy(protocol);
        boolean inTick = legacy || mobType >= 0 && !MobSizes.slime(mobType);
        if (movedSeq == MOVES && !optional) {
            moved();
        } else if (movedSeq >= 0L && movedSeq < ackedLo && (mobSeq < 0L || !legacy)) {
            // An animal gets its size after the tick's step towards the update: the box is in place a tick later.
            if (mobSeq < 0L || !inTick) {
                moved();
            } else if (!optional) {
                movedSeq = MOVES;
            }
        }
        if (mobSeq >= 0L && mobSeq < ackedLo && !(optional && inTick)) {
            mobSeq = -1L;
            if (legacy) {
                halfWidth = movedHalfWidth;
            }
            height = standingHeight;
        }
        if (sizeSeq >= 0L && sizeSeq < ackedLo) {
            settle();
        }
        if (!flagsAcked && flagsSeq < ackedLo) {
            flagsAcked = true;
            height = pose();
        }
    }

    private void moved() {
        movedSeq = MOVED;
        halfWidth = movedHalfWidth;
        corner = movedHalfWidth;
    }

    /** Whether a modern server told this player's pose or scale. */
    boolean sized() {
        return lowHeight != 0.0D;
    }

    /** Whether the client may still show an earlier pose or scale, or a mob in an earlier size. */
    boolean changing() {
        return sizeSeq >= 0L || mobSeq >= 0L;
    }

    void copyFrom(EntitySize from) {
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
        sizeSeq = from.sizeSeq;
        lowHeight = from.lowHeight;
        movedHalfWidth = from.movedHalfWidth;
        movedSeq = from.movedSeq;
        mobSize = from.mobSize;
        mobSeq = from.mobSeq;
        corner = from.corner;
        leastHeight = from.leastHeight;
        protocol = from.protocol;
    }

    /**
     * The flag byte from a spawn or {@code S1C}, written after transaction {@code seqBefore}. A change of the sneak bit
     * shows the standing box until the client has certainly processed it (the larger box: the crouching one is inside
     * it), then the box of the flag ({@link #setPoses}).
     */
    void onFlags(int flags, long seqBefore) {
        if (((flags ^ this.flags) & SNEAKING) != 0) {
            flagsSeq = seqBefore;
            flagsAcked = false;
            height = standingHeight;
        }
        this.flags = flags;
        sneaked |= (flags & SNEAKING) != 0;
    }

    /** Whether the viewer gives a sneaking player the crouching pose (1.14+); never for a mob. */
    void setPoses(boolean on) {
        poses = on && mobType < 0;
        height = pose();
    }

    /** Whether the viewer shrinks a sneaking player to {@link #SNEAKING_HEIGHT} (1.9-1.13.2); never a mob. */
    void setShrinks(boolean on) {
        shrinks = on && mobType < 0;
    }

    /**
     * The pose from a modern server's metadata ({@link ConnectionEvents#serverEntityPose}), written after transaction
     * {@code seqBefore}. Until the client has certainly processed it, the box is the larger of both.
     */
    void onPose(int pose, long seqBefore) {
        this.shownPose = pose;
        resize(seqBefore);
    }

    /** The {@code scale} attribute ({@link ConnectionEvents#ATTRIBUTE_SCALE}), as {@link #onPose}. */
    void onScale(double scale, long seqBefore) {
        this.scale = (float) scale;
        resize(seqBefore);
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
    private void settle() {
        sizeSeq = -1L;
        halfWidth = posedHalfWidth();
        height = posedHeight();
        lowHeight = height;
    }

    /** {@code EntityDimensions} of {@code Avatar.POSES}, scaled as {@code LivingEntity.getDimensions} does. */
    private double posedHalfWidth() {
        return (double) ((fixedBox() ? 0.2F : 0.6F * scale) / 2.0F);
    }

    private double posedHeight() {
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
     * The least height the client may show the box with now, for proofs that the box is in the way ({@link #height} is
     * the greatest, for proofs that a ray missed it). 1.14+: the crouching one from the sneak flag until the client has
     * certainly processed its end. 1.9-1.13.2 grow the box back only once it is free of blocks
     * ({@code EntityPlayer.updateSize}), which a box 1/32 inside the wall it stands at is not: the sneaking one from the
     * first sneak on.
     */
    double certainHeight() {
        if (lowHeight != 0.0D) {
            return lowHeight; // a modern server's pose and scale
        }
        if (mobSeq >= 0L) {
            return leastHeight;
        }
        if (poses) {
            return (flags & SNEAKING) != 0 || !flagsAcked ? CROUCHING_HEIGHT : standingHeight;
        }
        return shrinks && sneaked ? SNEAKING_HEIGHT : standingHeight;
    }

    private double pose() {
        return poses && flagsAcked && (flags & SNEAKING) != 0 ? CROUCHING_HEIGHT : standingHeight;
    }

    /** Writes the size of a slime or a baby after its spawn. */
    void writeMobSize(ConnectionEvents out, long nanos, int entityId) {
        if (mobSize == MobSizes.BABY) {
            out.serverMobBaby(nanos, entityId, true);
        } else if (mobSize != MobSizes.GROWN) {
            out.serverSlimeSize(nanos, entityId, mobSize);
        }
    }

    /** Writes what decides its box after its spawn: the flags or the pose and scale last sent. */
    void writeSize(ConnectionEvents out, long nanos, int entityId) {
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
}
