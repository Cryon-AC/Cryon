package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

/** Ignores every event; extend it to observe only some (for example as the second half of a tee). */
public class NoOpConnectionEvents implements ConnectionEvents {

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                             boolean hasLook, float yaw, float pitch, boolean onGround) {
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
    }

    @Override
    public void clientSwing(long nanos) {
    }

    @Override
    public void clientDigging(long nanos, int action) {
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
    }

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
    }

    @Override
    public void serverRespawn(long nanos) {
    }

    @Override
    public void serverSelfDeath(long nanos) {
    }

    @Override
    public void serverFishBite(long nanos) {
    }

    @Override
    public void serverGameMode(long nanos, int gameMode) {
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
    }

    @Override
    public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {

    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
    }

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
    }

    @Override
    public void clientStatus(long nanos, int action) {
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
    }

    @Override
    public void serverCloseWindow(long nanos, int windowId) {
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
    }

    @Override
    public void traceItemUse(long nanos, int kind) {
    }

    @Override
    public void serverSetSlot(long nanos, int windowId, int slot) {
    }

    @Override
    public void serverWindowItems(long nanos, int windowId) {
    }

    @Override
    public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
    }

    @Override
    public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
    }
}
