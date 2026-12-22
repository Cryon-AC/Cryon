package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.RidingTracker;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * ReachB's bound for an attack where the attacker or the target may ride ({@code AttackResult.Status.VEHICLE}). A
 * 1.8.9 rider is wherever its vehicle is on the client: {@code Entity.updateRidden} runs the vehicle's tick and then
 * {@code updateRiderPosition}, which puts the rider at the vehicle's position plus {@code getMountedYOffset()} (the
 * vehicle's height times 0.75, a spider's times 0.5) plus the rider's {@code getYOffset()} (-0.35 for a player); a
 * rearing horse moves it up to 0.7 forward and 0.15 up. Players and the tracked mobs ({@link MobSizes}) are
 * interpolated on the client exactly as the {@link EntityTracker}s model them, so a rider lies in the box of its
 * vehicle's branches shifted by that seat. While a mount or dismount is unprocessed, the state before it counts too.
 *
 * <p>The bound is the gap between the box of every eye the client may have picked with and the box of every hitbox it
 * may show the target in: coarse, never above the true distance. NaN when the vehicle's position or seat is not modelled
 * or the riding state is ambiguous. No allocation.
 */
final class RidingReach {

    /** {@code EntityPlayer.getYOffset()}: a player sits this far below its vehicle's mounted offset. */
    static final double PLAYER_Y_OFFSET = -0.35D;
    /** {@code EntityHorse.updateRiderPosition} while rearing: forward 0.7, up 0.15 (times the rearing amount). */
    static final double HORSE_REAR_FORWARD = 0.7D;
    static final double HORSE_REAR_UP = 0.15D;
    /** {@code EntityAgeable} children (and baby zombies) are half size: their mounted offset can be half as high. */
    private static final double CHILD_SCALE = 0.5D;
    private static final int TYPE_SPIDER = 52;
    private static final int TYPE_CAVE_SPIDER = 59;
    private static final int TYPE_CHICKEN = 93;
    private static final int TYPE_HORSE = 100;
    private static final int PROTOCOL_1_8 = 47;
    private static final int MAX_EYES = 3;

    private final PlayerContext owner;
    private final SelfState self;
    private final EntityTracker entities;
    private final EntityTracker mobs;
    private final AttackGeometry geometry;
    private final double[] positions = new double[6];
    /** The last {@link #seat}: horizontal reach, lowest and highest feet offset above the vehicle's position. */
    private double seatHorizontal;
    private double seatLow;
    private double seatHigh;
    private final double[] eyeRange = new double[2];
    private final double[] eyes = new double[MAX_EYES * 6];
    private final double[] eyeSlack = new double[MAX_EYES];
    private final double[] eye = new double[6];
    private final double[] riderBoxes = new double[2 * 6];

    RidingReach(PlayerContext owner, SelfState self, EntityTracker entities, EntityTracker mobs,
                AttackGeometry geometry) {
        this.owner = owner;
        this.self = self;
        this.entities = entities;
        this.mobs = mobs;
        this.geometry = geometry;
    }

    /**
     * Lower bound on the distance from the attacker's eye to {@code target} ({@code targetId}) for the tick being
     * resolved (before the entities move), or NaN when it cannot be bounded. Call after {@code AttackQueue.pose()}.
     */
    double distance(int targetId, TrackedPlayer target) {
        if (owner.protocol() != PROTOCOL_1_8 || !self.hasPosition()) {
            return Double.NaN;
        }
        RidingTracker riding = owner.riding();
        long acked = owner.pickAcked();
        int selfId = owner.selfEntityId();

        // Every eye the client may have picked with.
        int eyeCount = 0;
        if (selfId == -1 || !riding.possiblyRiding(selfId, acked)) {
            footEye(eyeCount++);
        } else {
            if (!riding.known(selfId, acked) || riding.unplaced(selfId)) {
                return Double.NaN;
            }
            if (riding.possiblyOnFoot(selfId, acked)) {
                footEye(eyeCount++);
            }
            for (int which = 0; which < 2; which++) {
                int vehicle = riding.possibleVehicle(selfId, acked, which);
                if (vehicle == -1) {
                    continue;
                }
                if (vehicle == selfId || !vehicle(vehicle, acked)) {
                    return Double.NaN;
                }
                int o = eyeCount * 6;
                eyes[o] = positions[0] - seatHorizontal;
                eyes[o + 1] = positions[1] + seatLow + SelfState.EYE_HEIGHT_SNEAKING;
                eyes[o + 2] = positions[2] - seatHorizontal;
                eyes[o + 3] = positions[3] + seatHorizontal;
                eyes[o + 4] = positions[4] + seatHigh + SelfState.EYE_HEIGHT;
                eyes[o + 5] = positions[5] + seatHorizontal;
                eyeSlack[eyeCount] = 0.0D;
                eyeCount++;
            }
        }

        // Every box the client may show the target in: on foot (its own branches), on a vehicle (a player rider).
        boolean targetOnFoot = true;
        int riderCount = 0;
        if (riding.possiblyRiding(targetId, acked)) {
            if (target.mobType() >= 0 || !riding.known(targetId, acked) || riding.unplaced(targetId)) {
                return Double.NaN;
            }
            targetOnFoot = riding.possiblyOnFoot(targetId, acked);
            for (int which = 0; which < 2; which++) {
                int vehicle = riding.possibleVehicle(targetId, acked, which);
                if (vehicle == -1) {
                    continue;
                }
                if (vehicle == targetId || !vehicle(vehicle, acked)) {
                    return Double.NaN;
                }
                int o = riderCount * 6;
                riderBoxes[o] = positions[0] - seatHorizontal - Aabb.PLAYER_HALF_WIDTH;
                riderBoxes[o + 1] = positions[1] + seatLow;
                riderBoxes[o + 2] = positions[2] - seatHorizontal - Aabb.PLAYER_HALF_WIDTH;
                riderBoxes[o + 3] = positions[3] + seatHorizontal + Aabb.PLAYER_HALF_WIDTH;
                riderBoxes[o + 4] = positions[4] + seatHigh + Aabb.PLAYER_HEIGHT;
                riderBoxes[o + 5] = positions[5] + seatHorizontal + Aabb.PLAYER_HALF_WIDTH;
                riderCount++;
            }
        }
        if (targetOnFoot) {
            target.positionBox(false, positions);
        }

        double best = Double.POSITIVE_INFINITY;
        for (int e = 0; e < eyeCount; e++) {
            System.arraycopy(eyes, e * 6, eye, 0, 6);
            if (targetOnFoot) {
                double w = target.halfWidth();
                best = Math.min(best, geometry.boxPointDistance(eye, eyeSlack[e], positions[0] - w, positions[1],
                        positions[2] - w, positions[3] + w, positions[4] + target.height(), positions[5] + w));
            }
            for (int t = 0; t < riderCount; t++) {
                int o = t * 6;
                best = Math.min(best, geometry.boxPointDistance(eye, eyeSlack[e], riderBoxes[o], riderBoxes[o + 1],
                        riderBoxes[o + 2], riderBoxes[o + 3], riderBoxes[o + 4], riderBoxes[o + 5]));
            }
        }
        return best == Double.POSITIVE_INFINITY ? Double.NaN : best;
    }

    /** Eye slot {@code slot}: the attacker on foot, at its reported position with the eye heights of its sneak state. */
    private void footEye(int slot) {
        geometry.eyeRange(self.sneaking(), self.eyeHeightUncertain(), eyeRange);
        int o = slot * 6;
        eyes[o] = self.baseX();
        eyes[o + 1] = self.baseY() + eyeRange[0];
        eyes[o + 2] = self.baseZ();
        eyes[o + 3] = self.baseX();
        eyes[o + 4] = self.baseY() + eyeRange[1];
        eyes[o + 5] = self.baseZ();
        eyeSlack[slot] = geometry.omissionSlack(self.positionExact());
    }

    /**
     * The box of every position the client can show vehicle {@code id} at now in {@link #positions}, and its seat;
     * false if the vehicle is not tracked, not certainly on the client, or its seat is not modelled.
     */
    private boolean vehicle(int id, long acked) {
        TrackedPlayer v = entities.get(id);
        if (v == null) {
            v = mobs.get(id);
        }
        if (v == null || !v.spawnedOnClient(acked) || !seat(v.mobType())) {
            return false;
        }
        v.positionBox(false, positions);
        return true;
    }

    /** Fills the seat of a player on a vehicle of {@code mobType} (-1: a player); false if not modelled. */
    boolean seat(int mobType) {
        if (mobType < 0) {
            double offset = Aabb.PLAYER_HEIGHT * 0.75D + PLAYER_Y_OFFSET;
            seatHorizontal = 0.0D;
            seatLow = offset;
            seatHigh = offset;
            return true;
        }
        if (!MobSizes.tracked(mobType) || mobType == TYPE_CHICKEN) {
            return false;
        }
        double height = MobSizes.height(mobType);
        double factor = mobType == TYPE_SPIDER || mobType == TYPE_CAVE_SPIDER ? 0.5D : 0.75D;
        seatHorizontal = 0.0D;
        seatLow = height * CHILD_SCALE * factor + PLAYER_Y_OFFSET;
        seatHigh = height * factor + PLAYER_Y_OFFSET;
        if (mobType == TYPE_HORSE) {
            seatHorizontal = HORSE_REAR_FORWARD;
            seatHigh += HORSE_REAR_UP;
        }
        return true;
    }

    /**
     * Where a dismount puts a rider of vehicle {@code id} ({@code Entity.mountEntity(null)}: the vehicle's x and z, its
     * box's bottom plus its height), for every position the client can show the vehicle at until it processes the
     * dismount (its branches and queued targets), in {@code out} (min x, y, z, max x, y, z). False if not tracked.
     */
    boolean dismountBox(int id, double[] out) {
        TrackedPlayer v = entities.get(id);
        if (v == null) {
            v = mobs.get(id);
        }
        if (v == null) {
            return false;
        }
        v.positionBox(true, out);
        double height = v.mobType() < 0 ? Aabb.PLAYER_HEIGHT : MobSizes.height(v.mobType());
        double low = v.mobType() < 0 ? height : height * CHILD_SCALE;
        out[1] += low;
        out[4] += height;
        return true;
    }
}
