package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

/** Forwards every event to two sinks in order (e.g. a {@link TraceWriter} and the live player context). */
public final class ConnectionEventsTee implements ConnectionEvents {

    private final ConnectionEvents first;
    private final ConnectionEvents second;

    public ConnectionEventsTee(ConnectionEvents first, ConnectionEvents second) {
        this.first = first;
        this.second = second;
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                             boolean hasLook, float yaw, float pitch, boolean onGround) {
        first.clientFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround);
        second.clientFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround);
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        first.clientAttack(nanos, entityId);
        second.clientAttack(nanos, entityId);
    }

    @Override
    public void clientSwing(long nanos) {
        first.clientSwing(nanos);
        second.clientSwing(nanos);
    }

    @Override
    public void clientDigging(long nanos, int action) {
        first.clientDigging(nanos, action);
        second.clientDigging(nanos, action);
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        first.clientBlockPlace(nanos, face);
        second.clientBlockPlace(nanos, face);
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        first.clientEntityAction(nanos, action);
        second.clientEntityAction(nanos, action);
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        first.clientTransaction(nanos, windowId, actionId, accepted);
        second.clientTransaction(nanos, windowId, actionId, accepted);
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        first.clientKeepAlive(nanos, id);
        second.clientKeepAlive(nanos, id);
    }

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        first.serverTransaction(nanos, windowId, actionId, accepted);
        second.serverTransaction(nanos, windowId, actionId, accepted);
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        first.serverKeepAlive(nanos, id);
        second.serverKeepAlive(nanos, id);
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        first.serverSpawnPlayer(nanos, entityId, fixedX, fixedY, fixedZ);
        second.serverSpawnPlayer(nanos, entityId, fixedX, fixedY, fixedZ);
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        first.serverEntityRelativeMove(nanos, entityId, deltaX, deltaY, deltaZ, onGround);
        second.serverEntityRelativeMove(nanos, entityId, deltaX, deltaY, deltaZ, onGround);
    }

    @Override
    public void serverEntityRotation(long nanos, int entityId, boolean onGround) {
        first.serverEntityRotation(nanos, entityId, onGround);
        second.serverEntityRotation(nanos, entityId, onGround);
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        first.serverEntityTeleport(nanos, entityId, fixedX, fixedY, fixedZ, onGround);
        second.serverEntityTeleport(nanos, entityId, fixedX, fixedY, fixedZ, onGround);
    }

    @Override
    public void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
        first.serverEntitySpawn(nanos, entityId, type, x, y, z);
        second.serverEntitySpawn(nanos, entityId, type, x, y, z);
    }

    @Override
    public void serverEntityBody(long nanos, int entityId, double x, double y, double z, double halfWidth,
                                 double height) {
        first.serverEntityBody(nanos, entityId, x, y, z, halfWidth, height);
        second.serverEntityBody(nanos, entityId, x, y, z, halfWidth, height);
    }

    @Override
    public void serverEntityPushes(long nanos, int entityId) {
        first.serverEntityPushes(nanos, entityId);
        second.serverEntityPushes(nanos, entityId);
    }

    @Override
    public void serverEntityBoat(long nanos, int entityId, double halfWidth) {
        first.serverEntityBoat(nanos, entityId, halfWidth);
        second.serverEntityBoat(nanos, entityId, halfWidth);
    }

    @Override
    public void serverSpawnFireball(long nanos, int entityId, int type, double x, double y, double z, double speedX,
                                    double speedY, double speedZ) {
        first.serverSpawnFireball(nanos, entityId, type, x, y, z, speedX, speedY, speedZ);
        second.serverSpawnFireball(nanos, entityId, type, x, y, z, speedX, speedY, speedZ);
    }

    @Override
    public void serverFireballMotion(long nanos, int entityId, boolean power, double x, double y, double z) {
        first.serverFireballMotion(nanos, entityId, power, x, y, z);
        second.serverFireballMotion(nanos, entityId, power, x, y, z);
    }

    @Override
    public void serverEntityStep(long nanos, int entityId, int ticks, boolean more) {
        first.serverEntityStep(nanos, entityId, ticks, more);
        second.serverEntityStep(nanos, entityId, ticks, more);
    }

    @Override
    public void serverEntityStartsAtOnce(long nanos, int entityId) {
        first.serverEntityStartsAtOnce(nanos, entityId);
        second.serverEntityStartsAtOnce(nanos, entityId);
    }

    @Override
    public void serverEntityDelta(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        first.serverEntityDelta(nanos, entityId, deltaX, deltaY, deltaZ, onGround);
        second.serverEntityDelta(nanos, entityId, deltaX, deltaY, deltaZ, onGround);
    }

    @Override
    public void serverEntityPosition(long nanos, int entityId, double x, double y, double z, boolean base,
                                     boolean onGround) {
        first.serverEntityPosition(nanos, entityId, x, y, z, base, onGround);
        second.serverEntityPosition(nanos, entityId, x, y, z, base, onGround);
    }

    @Override
    public void serverEntityPose(long nanos, int entityId, int pose) {
        first.serverEntityPose(nanos, entityId, pose);
        second.serverEntityPose(nanos, entityId, pose);
    }

    @Override
    public void serverEntityShield(long nanos, int entityId, boolean up) {
        first.serverEntityShield(nanos, entityId, up);
        second.serverEntityShield(nanos, entityId, up);
    }

    @Override
    public void serverEntityAttribute(long nanos, int entityId, int attribute, double value) {
        first.serverEntityAttribute(nanos, entityId, attribute, value);
        second.serverEntityAttribute(nanos, entityId, attribute, value);
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        first.serverDestroyEntities(nanos, entityIds);
        second.serverDestroyEntities(nanos, entityIds);
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
        first.serverPlayerPosLook(nanos, x, y, z, yaw, pitch, relativeFlags);
        second.serverPlayerPosLook(nanos, x, y, z, yaw, pitch, relativeFlags);
    }

    @Override
    public void serverTeleport(long nanos, int id, double x, double y, double z, double vx, double vy, double vz,
                               float yaw, float pitch, int relativeFlags) {
        first.serverTeleport(nanos, id, x, y, z, vx, vy, vz, yaw, pitch, relativeFlags);
        second.serverTeleport(nanos, id, x, y, z, vx, vy, vz, yaw, pitch, relativeFlags);
    }

    @Override
    public void serverRotation(long nanos, float yaw, float pitch, int flags) {
        first.serverRotation(nanos, yaw, pitch, flags);
        second.serverRotation(nanos, yaw, pitch, flags);
    }

    @Override
    public void clientTeleportConfirm(long nanos, int id) {
        first.clientTeleportConfirm(nanos, id);
        second.clientTeleportConfirm(nanos, id);
    }

    @Override
    public void serverTickRate(long nanos, float rate, boolean frozen) {
        first.serverTickRate(nanos, rate, frozen);
        second.serverTickRate(nanos, rate, frozen);
    }

    @Override
    public void serverTickSteps(long nanos, int steps) {
        first.serverTickSteps(nanos, steps);
        second.serverTickSteps(nanos, steps);
    }

    @Override
    public void serverRespawnKeeps(long nanos, int kept) {
        first.serverRespawnKeeps(nanos, kept);
        second.serverRespawnKeeps(nanos, kept);
    }

    @Override
    public void serverRespawn(long nanos) {
        first.serverRespawn(nanos);
        second.serverRespawn(nanos);
    }

    @Override
    public void serverUseDone(long nanos) {
        first.serverUseDone(nanos);
        second.serverUseDone(nanos);
    }

    @Override
    public void serverSelfDeath(long nanos) {
        first.serverSelfDeath(nanos);
        second.serverSelfDeath(nanos);
    }

    @Override
    public void serverFishBite(long nanos) {
        first.serverFishBite(nanos);
        second.serverFishBite(nanos);
    }

    @Override
    public void clientRidingJump(long nanos, int boost) {
        first.clientRidingJump(nanos, boost);
        second.clientRidingJump(nanos, boost);
    }

    @Override
    public void serverVehicle(long nanos, int entityId, int kind, float width, float height, float speed, float step,
                              float jump, double gravity) {
        first.serverVehicle(nanos, entityId, kind, width, height, speed, step, jump, gravity);
        second.serverVehicle(nanos, entityId, kind, width, height, speed, step, jump, gravity);
    }

    @Override
    public void clientVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        first.clientVehicleMove(nanos, x, y, z, yaw, pitch);
        second.clientVehicleMove(nanos, x, y, z, yaw, pitch);
    }

    @Override
    public void serverVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        first.serverVehicleMove(nanos, x, y, z, yaw, pitch);
        second.serverVehicleMove(nanos, x, y, z, yaw, pitch);
    }

    @Override
    public void serverVehicleMotion(long nanos, int entityId, double x, double y, double z) {
        first.serverVehicleMotion(nanos, entityId, x, y, z);
        second.serverVehicleMotion(nanos, entityId, x, y, z);
    }

    @Override
    public void serverVehicleTeleport(long nanos, int entityId) {
        first.serverVehicleTeleport(nanos, entityId);
        second.serverVehicleTeleport(nanos, entityId);
    }

    @Override
    public void clientSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        first.clientSteerVehicle(nanos, strafe, forward, jump, unmount);
        second.clientSteerVehicle(nanos, strafe, forward, jump, unmount);
    }

    @Override
    public void joinPing(long nanos, long rttNanos) {
        first.joinPing(nanos, rttNanos);
        second.joinPing(nanos, rttNanos);
    }

    @Override
    public void clientVersion(long nanos, int protocol) {
        first.clientVersion(nanos, protocol);
        second.clientVersion(nanos, protocol);
    }

    @Override
    public void serverVersion(long nanos, int protocol) {
        first.serverVersion(nanos, protocol);
        second.serverVersion(nanos, protocol);
    }

    @Override
    public void serverSpawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
        first.serverSpawnMob(nanos, entityId, type, fixedX, fixedY, fixedZ);
        second.serverSpawnMob(nanos, entityId, type, fixedX, fixedY, fixedZ);
    }

    @Override
    public void serverSpawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX,
                                  int speedY, int speedZ) {
        first.serverSpawnObject(nanos, entityId, type, fixedX, fixedY, fixedZ, speedX, speedY, speedZ);
        second.serverSpawnObject(nanos, entityId, type, fixedX, fixedY, fixedZ, speedX, speedY, speedZ);
    }

    @Override
    public void serverSpawnHanging(long nanos, int entityId, int width, int height, int x, int y, int z, int facing) {
        first.serverSpawnHanging(nanos, entityId, width, height, x, y, z, facing);
        second.serverSpawnHanging(nanos, entityId, width, height, x, y, z, facing);
    }

    @Override
    public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude, int pingMillis,
                          String detail) {
        first.traceFlag(nanos, check, confirmed, count, magnitude, pingMillis, detail);
        second.traceFlag(nanos, check, confirmed, count, magnitude, pingMillis, detail);
    }

    @Override
    public void clientClickPoint(long nanos, boolean offHand, int x, int y, int z, int face, float cursorX,
                                 float cursorY, float cursorZ) {
        first.clientClickPoint(nanos, offHand, x, y, z, face, cursorX, cursorY, cursorZ);
        second.clientClickPoint(nanos, offHand, x, y, z, face, cursorX, cursorY, cursorZ);
    }

    @Override
    public void clientBlockSequence(long nanos, int sequence) {
        first.clientBlockSequence(nanos, sequence);
        second.clientBlockSequence(nanos, sequence);
    }

    @Override
    public void serverRodPull(long nanos) {
        first.serverRodPull(nanos);
        second.serverRodPull(nanos);
    }

    @Override
    public void serverPiston(long nanos, int x, int y, int z) {
        first.serverPiston(nanos, x, y, z);
        second.serverPiston(nanos, x, y, z);
    }

    @Override
    public void serverTotemPop(long nanos) {
        first.serverTotemPop(nanos);
        second.serverTotemPop(nanos);
    }

    @Override
    public void serverOffhandTotem(long nanos, int flags) {
        first.serverOffhandTotem(nanos, flags);
        second.serverOffhandTotem(nanos, flags);
    }

    @Override
    public void serverHotbarItems(long nanos, int flags) {
        first.serverHotbarItems(nanos, flags);
        second.serverHotbarItems(nanos, flags);
    }

    @Override
    public void serverSpareTotems(long nanos, long slots, int real) {
        first.serverSpareTotems(nanos, slots, real);
        second.serverSpareTotems(nanos, slots, real);
    }

    @Override
    public void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
        first.clientOffhand(nanos, kind, item, use, x, y, z, face);
        second.clientOffhand(nanos, kind, item, use, x, y, z, face);
    }

    @Override
    public void traceUsedItem(long nanos, int itemId, int data) {
        first.traceUsedItem(nanos, itemId, data);
        second.traceUsedItem(nanos, itemId, data);
    }

    @Override
    public void clientHiddenAttack(long nanos, int entityId) {
        first.clientHiddenAttack(nanos, entityId);
        second.clientHiddenAttack(nanos, entityId);
    }

    @Override
    public void serverSelfFlags(long nanos, int flags) {
        first.serverSelfFlags(nanos, flags);
        second.serverSelfFlags(nanos, flags);
    }

    @Override
    public void clientUseRotation(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        first.clientUseRotation(nanos, x, y, z, yaw, pitch, onGround);
        second.clientUseRotation(nanos, x, y, z, yaw, pitch, onGround);
    }

    @Override
    public void clientTickEnd(long nanos) {
        first.clientTickEnd(nanos);
        second.clientTickEnd(nanos);
    }

    @Override
    public void socketSample(long nanos, long readNanos, int peer, long writtenNanos, long inOrderSince, int rttMicros,
                             int queuedBytes) {
        first.socketSample(nanos, readNanos, peer, writtenNanos, inOrderSince, rttMicros, queuedBytes);
        second.socketSample(nanos, readNanos, peer, writtenNanos, inOrderSince, rttMicros, queuedBytes);
    }

    @Override
    public void serverTransactionWaits(long nanos) {
        first.serverTransactionWaits(nanos);
        second.serverTransactionWaits(nanos);
    }

    @Override
    public void clientInput(long nanos, int flags) {
        first.clientInput(nanos, flags);
        second.clientInput(nanos, flags);
    }

    @Override
    public void clientTickDone(long nanos) {
        first.clientTickDone(nanos);
        second.clientTickDone(nanos);
    }

    @Override
    public void clientViaSettings(long nanos, int settings) {
        first.clientViaSettings(nanos, settings);
        second.clientViaSettings(nanos, settings);
    }

    @Override
    public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
            double newDiameter, long lerpMillis, int worldSize) {
        first.serverWorldBorder(nanos, action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize);
        second.serverWorldBorder(nanos, action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize);
    }

    @Override
    public void serverEntityFlags(long nanos, int entityId, int flags) {
        first.serverEntityFlags(nanos, entityId, flags);
        second.serverEntityFlags(nanos, entityId, flags);
    }

    @Override
    public void serverFishSignal(long nanos, int kind, int hookId, int b, int c, int d) {
        first.serverFishSignal(nanos, kind, hookId, b, c, d);
        second.serverFishSignal(nanos, kind, hookId, b, c, d);
    }

    @Override
    public void clientRawFields(long nanos, int kind, int a, int b, int c, int d, int e) {
        first.clientRawFields(nanos, kind, a, b, c, d, e);
        second.clientRawFields(nanos, kind, a, b, c, d, e);
    }

    @Override
    public void clientClickAction(long nanos, int actionNumber) {
        first.clientClickAction(nanos, actionNumber);
        second.clientClickAction(nanos, actionNumber);
    }

    @Override
    public void clientClickedItem(long nanos, int itemId) {
        first.clientClickedItem(nanos, itemId);
        second.clientClickedItem(nanos, itemId);
    }

    @Override
    public void statusPing(long nanos, long rttNanos, long ageNanos) {
        first.statusPing(nanos, rttNanos, ageNanos);
        second.statusPing(nanos, rttNanos, ageNanos);
    }

    @Override
    public void clientAbilities(long nanos, int flags) {
        first.clientAbilities(nanos, flags);
        second.clientAbilities(nanos, flags);
    }

    @Override
    public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
        first.clientInteractEntity(nanos, entityId, at, x, y, z);
        second.clientInteractEntity(nanos, entityId, at, x, y, z);
    }

    @Override
    public void serverHealth(long nanos, float health, int food) {
        first.serverHealth(nanos, health, food);
        second.serverHealth(nanos, health, food);
    }

    @Override
    public void serverGameMode(long nanos, int gameMode) {
        first.serverGameMode(nanos, gameMode);
        second.serverGameMode(nanos, gameMode);
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        first.serverJoinGame(nanos, selfEntityId);
        second.serverJoinGame(nanos, selfEntityId);
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        first.serverAttachEntity(nanos, entityId, vehicleId);
        second.serverAttachEntity(nanos, entityId, vehicleId);
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
        first.serverCamera(nanos, entityId);
        second.serverCamera(nanos, entityId);
    }

    @Override
    public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        first.traceSelfState(nanos, x, y, z, yaw, pitch, onGround);
        second.traceSelfState(nanos, x, y, z, yaw, pitch, onGround);

    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
        first.serverEntityVelocity(nanos, entityId, velX, velY, velZ);
        second.serverEntityVelocity(nanos, entityId, velX, velY, velZ);
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
        first.serverExplosion(nanos, motionX, motionY, motionZ);
        second.serverExplosion(nanos, motionX, motionY, motionZ);
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        first.serverEntityEffect(nanos, entityId, effectId, amplifier);
        second.serverEntityEffect(nanos, entityId, effectId, amplifier);
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        first.serverRemoveEntityEffect(nanos, entityId, effectId);
        second.serverRemoveEntityEffect(nanos, entityId, effectId);
    }

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        first.clientHeldItemChange(nanos, slot);
        second.clientHeldItemChange(nanos, slot);
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
        first.clientWindowClick(nanos, windowId, slot, button, mode);
        second.clientWindowClick(nanos, windowId, slot, button, mode);
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        first.clientCloseWindow(nanos, windowId);
        second.clientCloseWindow(nanos, windowId);
    }

    @Override
    public void clientStatus(long nanos, int action) {
        first.clientStatus(nanos, action);
        second.clientStatus(nanos, action);
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
        first.serverOpenWindow(nanos, windowId);
        second.serverOpenWindow(nanos, windowId);
    }

    @Override
    public void serverCloseWindow(long nanos, int windowId) {
        first.serverCloseWindow(nanos, windowId);
        second.serverCloseWindow(nanos, windowId);
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
        first.serverHeldItemChange(nanos, slot);
        second.serverHeldItemChange(nanos, slot);
    }

    @Override
    public void traceItemUse(long nanos, int kind) {
        first.traceItemUse(nanos, kind);
        second.traceItemUse(nanos, kind);
    }

    @Override
    public void serverSetSlot(long nanos, int windowId, int slot) {
        first.serverSetSlot(nanos, windowId, slot);
        second.serverSetSlot(nanos, windowId, slot);
    }

    @Override
    public void serverWindowItems(long nanos, int windowId) {
        first.serverWindowItems(nanos, windowId);
        second.serverWindowItems(nanos, windowId);
    }

    @Override
    public void serverSlotItem(long nanos, int windowId, int slot, int item) {
        first.serverSlotItem(nanos, windowId, slot, item);
        second.serverSlotItem(nanos, windowId, slot, item);
    }

    @Override
    public void serverOwnMotion(long nanos, boolean adds, double x, double y, double z) {
        first.serverOwnMotion(nanos, adds, x, y, z);
        second.serverOwnMotion(nanos, adds, x, y, z);
    }

    @Override
    public void serverRocket(long nanos, int entityId) {
        first.serverRocket(nanos, entityId);
        second.serverRocket(nanos, entityId);
    }

    @Override
    public void serverSelfUse(long nanos, int flags) {
        first.serverSelfUse(nanos, flags);
        second.serverSelfUse(nanos, flags);
    }

    @Override
    public void serverWindowKind(long nanos, boolean menu) {
        first.serverWindowKind(nanos, menu);
        second.serverWindowKind(nanos, menu);
    }

    @Override
    public void serverChestSlots(long nanos, int slots) {
        first.serverChestSlots(nanos, slots);
        second.serverChestSlots(nanos, slots);
    }

    @Override
    public void serverSlimeSize(long nanos, int entityId, int size) {
        first.serverSlimeSize(nanos, entityId, size);
        second.serverSlimeSize(nanos, entityId, size);
    }

    @Override
    public void serverMobBaby(long nanos, int entityId, boolean baby) {
        first.serverMobBaby(nanos, entityId, baby);
        second.serverMobBaby(nanos, entityId, baby);
    }

    @Override
    public void serverEntityLook(long nanos, int entityId, int yaw, int pitch) {
        first.serverEntityLook(nanos, entityId, yaw, pitch);
        second.serverEntityLook(nanos, entityId, yaw, pitch);
    }

    @Override
    public void serverEntityCue(long nanos, int entityId, int cue) {
        first.serverEntityCue(nanos, entityId, cue);
        second.serverEntityCue(nanos, entityId, cue);
    }

    @Override
    public void serverBlockBait(long nanos, int action, int x, int y, int z, int state) {
        first.serverBlockBait(nanos, action, x, y, z, state);
        second.serverBlockBait(nanos, action, x, y, z, state);
    }

    @Override
    public void serverOreBait(long nanos, int action, int place, int x, int y, int z) {
        first.serverOreBait(nanos, action, place, x, y, z);
        second.serverOreBait(nanos, action, place, x, y, z);
    }

    @Override
    public void serverDecoy(long nanos, int action, int decoyId, int realId, int value) {
        first.serverDecoy(nanos, action, decoyId, realId, value);
        second.serverDecoy(nanos, action, decoyId, realId, value);
    }

    @Override
    public void serverSlotKnockback(long nanos, int slot) {
        first.serverSlotKnockback(nanos, slot);
        second.serverSlotKnockback(nanos, slot);
    }

    @Override
    public void clientUsedStack(long nanos, int item) {
        first.clientUsedStack(nanos, item);
        second.clientUsedStack(nanos, item);
    }

    @Override
    public void serverViaAttackSpeed(long nanos, float speed) {
        first.serverViaAttackSpeed(nanos, speed);
        second.serverViaAttackSpeed(nanos, speed);
    }

    @Override
    public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
        first.digTarget(nanos, x, y, z, blockId, itemId, efficiency);
        second.digTarget(nanos, x, y, z, blockId, itemId, efficiency);
    }

    @Override
    public void digSpeed(long nanos, int block, float speed, float hardness, int flags) {
        first.digSpeed(nanos, block, speed, hardness, flags);
        second.digSpeed(nanos, block, speed, hardness, flags);
    }

    @Override
    public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        first.placeTarget(nanos, x, y, z, cursorX, cursorY, cursorZ);
        second.placeTarget(nanos, x, y, z, cursorX, cursorY, cursorZ);
    }

    @Override
    public void traceBlock(long nanos, int x, int y, int z, int state) {
        first.traceBlock(nanos, x, y, z, state);
        second.traceBlock(nanos, x, y, z, state);
    }

    @Override
    public void traceBlockState(long nanos, int state, double[] boxes, double[] outline, float friction, float speed,
                                float jump, int fluid, int traits) {
        first.traceBlockState(nanos, state, boxes, outline, friction, speed, jump, fluid, traits);
        second.traceBlockState(nanos, state, boxes, outline, friction, speed, jump, fluid, traits);
    }

    @Override
    public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
        first.traceChunk(nanos, kind, chunkX, chunkZ);
        second.traceChunk(nanos, kind, chunkX, chunkZ);
    }

    @Override
    public void traceEntityView(long nanos, int entityId, double minX, double minY, double minZ, double maxX,
                                double maxY, double maxZ) {
        first.traceEntityView(nanos, entityId, minX, minY, minZ, maxX, maxY, maxZ);
        second.traceEntityView(nanos, entityId, minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
        first.traceScan(nanos, reset, x0, y0, z0, x1, y1, z1);
        second.traceScan(nanos, reset, x0, y0, z0, x1, y1, z1);
    }

    @Override
    public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
        first.serverAbilities(nanos, flags, flySpeed, walkSpeed);
        second.serverAbilities(nanos, flags, flySpeed, walkSpeed);
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                    int[] operations) {
        first.serverMovementSpeed(nanos, base, uuidMost, uuidLeast, amounts, operations);
        second.serverMovementSpeed(nanos, base, uuidMost, uuidLeast, amounts, operations);
    }
}
