package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * Records that can start a new trace at any event: the {@link Keyframe} it starts with follows what the context does not
 * keep.
 */
abstract class KeyframeRecords extends TraceRecords {

    final Keyframe keyframe;

    KeyframeRecords(PlayerContext context) {
        this.keyframe = new Keyframe(context);
    }

    /** Written into every keyframe from now on, after the context's own records. */
    public void keyframeExtra(ReplayRecorder.KeyframeExtra extra) {
        keyframe.extra = extra;
    }

    // ---- events the next keyframe repeats, after their own record ----------------------------------------------

    @Override
    public void serverRespawn(long nanos) {
        super.serverRespawn(nanos);
        keyframe.onRespawn();
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        super.serverJoinGame(nanos, selfEntityId);
        keyframe.onJoin();
    }

    @Override
    public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
                                  double newDiameter, long lerpMillis, int worldSize) {
        super.serverWorldBorder(nanos, action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize);
        keyframe.onWorldBorder(nanos, action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize);
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        super.serverEntityEffect(nanos, entityId, effectId, amplifier);
        keyframe.onEffect(entityId, effectId, amplifier + 1);
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        super.serverRemoveEntityEffect(nanos, entityId, effectId);
        keyframe.onEffect(entityId, effectId, 0);
    }

    @Override
    public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
        super.serverAbilities(nanos, flags, flySpeed, walkSpeed);
        keyframe.onAbilities(flags, flySpeed, walkSpeed);
    }

    @Override
    public void serverVehicle(long nanos, int entityId, int kind, float width, float height, float speed, float step,
                              float jump, double gravity) {
        super.serverVehicle(nanos, entityId, kind, width, height, speed, step, jump, gravity);
        keyframe.onVehicle(entityId, kind, width, height, speed, step, jump, gravity);
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                    int[] operations) {
        super.serverMovementSpeed(nanos, base, uuidMost, uuidLeast, amounts, operations);
        keyframe.onMovementSpeed(base, uuidMost, uuidLeast, amounts, operations);
    }
}
