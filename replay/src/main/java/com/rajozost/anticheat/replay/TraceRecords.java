package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * Every event as its record in the {@link TraceFormat}, for whatever writes them: a whole trace ({@link TraceWriter}) or
 * the rolling buffer of the replays ({@link ReplayRecorder}).
 */
abstract class TraceRecords implements ConnectionEvents {

    /** Longest flag detail written; longer ones are cut (the full text is in {@code violations.log}). */
    public static final int MAX_FLAG_DETAIL = 240;

    /** Starts a record; the event adds its fields and calls {@link TraceRecord#end}. */
    abstract TraceRecord record(byte type, long nanos);

    /** A flag's detail as it is written. */
    String flagDetail(String detail) {
        return detail;
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                             boolean hasLook, float yaw, float pitch, boolean onGround) {
        TraceRecord r = record(TraceFormat.CLIENT_FLYING, nanos)
                .i8((hasPos ? 1 : 0) | (hasLook ? 2 : 0) | (onGround ? 4 : 0));
        if (hasPos) {
            r.f64(x).f64(y).f64(z);
        }
        if (hasLook) {
            r.f32(yaw).f32(pitch);
        }
        r.end();
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        record(TraceFormat.CLIENT_ATTACK, nanos).i32(entityId).end();
    }

    @Override
    public void clientSwing(long nanos) {
        record(TraceFormat.CLIENT_SWING, nanos).end();
    }

    @Override
    public void clientDigging(long nanos, int action) {
        record(TraceFormat.CLIENT_DIGGING, nanos).i8(action).end();
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        record(TraceFormat.CLIENT_BLOCK_PLACE, nanos).i8(face).end();
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        record(TraceFormat.CLIENT_ENTITY_ACTION, nanos).i32(action).end();
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        record(TraceFormat.CLIENT_TRANSACTION, nanos).i32(windowId).i16(actionId).bool(accepted).end();
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        record(TraceFormat.CLIENT_KEEP_ALIVE, nanos).i64(id).end();
    }

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        record(TraceFormat.SERVER_TRANSACTION, nanos).i32(windowId).i16(actionId).bool(accepted).end();
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        record(TraceFormat.SERVER_KEEP_ALIVE, nanos).i64(id).end();
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        record(TraceFormat.SERVER_SPAWN_PLAYER, nanos).i32(entityId).i32(fixedX).i32(fixedY).i32(fixedZ).end();
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        record(TraceFormat.SERVER_ENTITY_RELATIVE_MOVE, nanos).i32(entityId).i8(deltaX).i8(deltaY).i8(deltaZ)
                .bool(onGround).end();
    }

    @Override
    public void serverEntityRotation(long nanos, int entityId, boolean onGround) {
        record(TraceFormat.SERVER_ENTITY_ROTATION, nanos).i32(entityId).bool(onGround).end();
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        record(TraceFormat.SERVER_ENTITY_TELEPORT, nanos).i32(entityId).i32(fixedX).i32(fixedY).i32(fixedZ)
                .bool(onGround).end();
    }

    @Override
    public void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
        record(TraceFormat.SERVER_ENTITY_SPAWN, nanos).i32(entityId).i32(type).f64(x).f64(y).f64(z).end();
    }

    @Override
    public void serverSpawnFireball(long nanos, int entityId, int type, double x, double y, double z, double speedX,
                                    double speedY, double speedZ) {
        record(TraceFormat.SERVER_SPAWN_FIREBALL, nanos).i32(entityId).i8(type).f64(x).f64(y).f64(z).f64(speedX)
                .f64(speedY).f64(speedZ).end();
    }

    @Override
    public void serverFireballMotion(long nanos, int entityId, boolean power, double x, double y, double z) {
        record(TraceFormat.SERVER_FIREBALL_MOTION, nanos).i32(entityId).bool(power).f64(x).f64(y).f64(z).end();
    }

    @Override
    public void serverEntityStep(long nanos, int entityId, int ticks, boolean more) {
        record(TraceFormat.SERVER_ENTITY_STEP, nanos).i32(entityId).i8(ticks).bool(more).end();
    }

    @Override
    public void serverEntityStartsAtOnce(long nanos, int entityId) {
        record(TraceFormat.SERVER_ENTITY_STARTS_AT_ONCE, nanos).i32(entityId).end();
    }

    @Override
    public void serverEntityDelta(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        record(TraceFormat.SERVER_ENTITY_DELTA, nanos).i32(entityId).i16(deltaX).i16(deltaY).i16(deltaZ).bool(onGround)
                .end();
    }

    @Override
    public void serverEntityPosition(long nanos, int entityId, double x, double y, double z, boolean base,
                                     boolean onGround) {
        record(TraceFormat.SERVER_ENTITY_POSITION, nanos).i32(entityId).f64(x).f64(y).f64(z).bool(base).bool(onGround)
                .end();
    }

    @Override
    public void serverEntityPose(long nanos, int entityId, int pose) {
        record(TraceFormat.SERVER_ENTITY_POSE, nanos).i32(entityId).i8(pose).end();
    }

    @Override
    public void serverEntityShield(long nanos, int entityId, boolean up) {
        record(TraceFormat.SERVER_ENTITY_SHIELD, nanos).i32(entityId).i8(up ? 1 : 0).end();
    }

    @Override
    public void serverEntityAttribute(long nanos, int entityId, int attribute, double value) {
        record(TraceFormat.SERVER_ENTITY_ATTRIBUTE, nanos).i32(entityId).i8(attribute).f64(value).end();
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        TraceRecord r = record(TraceFormat.SERVER_DESTROY_ENTITIES, nanos).i32(entityIds.length);
        for (int id : entityIds) {
            r.i32(id);
        }
        r.end();
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
        record(TraceFormat.SERVER_PLAYER_POS_LOOK, nanos).f64(x).f64(y).f64(z).f32(yaw).f32(pitch).i8(relativeFlags)
                .end();
    }

    @Override
    public void serverTeleport(long nanos, int id, double x, double y, double z, double vx, double vy, double vz,
                               float yaw, float pitch, int relativeFlags) {
        record(TraceFormat.SERVER_TELEPORT, nanos).i32(id).f64(x).f64(y).f64(z).f64(vx).f64(vy).f64(vz).f32(yaw)
                .f32(pitch).i32(relativeFlags).end();
    }

    @Override
    public void serverRotation(long nanos, float yaw, float pitch, int flags) {
        record(TraceFormat.SERVER_ROTATION, nanos).f32(yaw).f32(pitch).i8(flags).end();
    }

    @Override
    public void clientTeleportConfirm(long nanos, int id) {
        record(TraceFormat.CLIENT_TELEPORT_CONFIRM, nanos).i32(id).end();
    }

    @Override
    public void serverTickRate(long nanos, float rate, boolean frozen) {
        record(TraceFormat.SERVER_TICK_RATE, nanos).f32(rate).bool(frozen).end();
    }

    @Override
    public void serverTickSteps(long nanos, int steps) {
        record(TraceFormat.SERVER_TICK_STEPS, nanos).i32(steps).end();
    }

    @Override
    public void serverRespawnKeeps(long nanos, int kept) {
        record(TraceFormat.SERVER_RESPAWN_KEEPS, nanos).i8(kept).end();
    }

    @Override
    public void serverRespawn(long nanos) {
        record(TraceFormat.SERVER_RESPAWN, nanos).end();
    }

    @Override
    public void serverUseDone(long nanos) {
        record(TraceFormat.SERVER_USE_DONE, nanos).end();
    }

    @Override
    public void serverSelfDeath(long nanos) {
        record(TraceFormat.SERVER_SELF_DEATH, nanos).end();
    }

    @Override
    public void serverFishBite(long nanos) {
        record(TraceFormat.SERVER_FISH_BITE, nanos).end();
    }

    @Override
    public void clientRidingJump(long nanos, int boost) {
        record(TraceFormat.CLIENT_RIDING_JUMP, nanos).i32(boost).end();
    }

    @Override
    public void serverVehicle(long nanos, int entityId, int kind, float width, float height, float speed, float step,
                              float jump, double gravity) {
        record(TraceFormat.SERVER_VEHICLE, nanos).i32(entityId).i8(kind).f32(width).f32(height).f32(speed).f32(step)
                .f32(jump).f64(gravity).end();
    }

    @Override
    public void clientVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        record(TraceFormat.CLIENT_VEHICLE_MOVE, nanos).f64(x).f64(y).f64(z).f32(yaw).f32(pitch).end();
    }

    @Override
    public void serverVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        record(TraceFormat.SERVER_VEHICLE_MOVE, nanos).f64(x).f64(y).f64(z).f32(yaw).f32(pitch).end();
    }

    @Override
    public void serverVehicleMotion(long nanos, int entityId, double x, double y, double z) {
        record(TraceFormat.SERVER_VEHICLE_MOTION, nanos).i32(entityId).f64(x).f64(y).f64(z).end();
    }

    @Override
    public void serverVehicleTeleport(long nanos, int entityId) {
        record(TraceFormat.SERVER_VEHICLE_TELEPORT, nanos).i32(entityId).end();
    }

    @Override
    public void clientSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        record(TraceFormat.CLIENT_STEER_VEHICLE, nanos).f32(strafe).f32(forward).i8((jump ? 1 : 0) | (unmount ? 2 : 0))
                .end();
    }

    @Override
    public void joinPing(long nanos, long rttNanos) {
        record(TraceFormat.JOIN_PING, nanos).i64(rttNanos).end();
    }

    @Override
    public void clientVersion(long nanos, int protocol) {
        record(TraceFormat.CLIENT_VERSION, nanos).i16(protocol).end();
    }

    @Override
    public void serverVersion(long nanos, int protocol) {
        record(TraceFormat.SERVER_VERSION, nanos).i32(protocol).end();
    }

    @Override
    public void serverSpawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
        record(TraceFormat.SERVER_SPAWN_MOB, nanos).i32(entityId).i16(type).i32(fixedX).i32(fixedY).i32(fixedZ).end();
    }

    @Override
    public void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
        record(TraceFormat.CLIENT_OFFHAND, nanos).i8(kind).i16(item).i8(use).i32(x).i32(y).i32(z).i8(face).end();
    }

    @Override
    public void serverSpawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX,
                                  int speedY, int speedZ) {
        record(TraceFormat.SERVER_SPAWN_OBJECT, nanos).i32(entityId).i8(type).i32(fixedX).i32(fixedY).i32(fixedZ)
                .i16(speedX).i16(speedY).i16(speedZ).end();
    }

    @Override
    public void serverSpawnHanging(long nanos, int entityId, int width, int height, int x, int y, int z, int facing) {
        record(TraceFormat.SERVER_SPAWN_HANGING, nanos).i32(entityId).i8(width).i8(height).i32(x).i16(y).i32(z)
                .i8(facing).end();
    }

    @Override
    public void clientClickPoint(long nanos, boolean offHand, int x, int y, int z, int face, float cursorX,
                                 float cursorY, float cursorZ) {
        record(TraceFormat.CLIENT_CLICK_POINT, nanos).bool(offHand).i32(x).i32(y).i32(z).i8(face).f32(cursorX)
                .f32(cursorY).f32(cursorZ).end();
    }

    @Override
    public void clientBlockSequence(long nanos, int sequence) {
        record(TraceFormat.CLIENT_BLOCK_SEQUENCE, nanos).i32(sequence).end();
    }

    @Override
    public void serverTotemPop(long nanos) {
        record(TraceFormat.SERVER_TOTEM_POP, nanos).end();
    }

    @Override
    public void serverRodPull(long nanos) {
        record(TraceFormat.SERVER_ROD_PULL, nanos).end();
    }

    @Override
    public void serverPiston(long nanos, int x, int y, int z) {
        record(TraceFormat.SERVER_PISTON, nanos).i32(x).i32(y).i32(z).end();
    }

    @Override
    public void serverOffhandTotem(long nanos, int flags) {
        record(TraceFormat.SERVER_OFFHAND_TOTEM, nanos).i8(flags).end();
    }

    @Override
    public void serverHotbarItems(long nanos, int flags) {
        record(TraceFormat.SERVER_HOTBAR_ITEMS, nanos).i8(flags).end();
    }

    @Override
    public void serverSpareTotems(long nanos, long slots, int real) {
        record(TraceFormat.SERVER_SPARE_TOTEMS, nanos).i64(slots).i8(real).end();
    }

    @Override
    public void traceUsedItem(long nanos, int itemId, int data) {
        record(TraceFormat.TRACE_USED_ITEM, nanos).i16(itemId).i16(data).end();
    }

    @Override
    public void clientHiddenAttack(long nanos, int entityId) {
        record(TraceFormat.CLIENT_HIDDEN_ATTACK, nanos).i32(entityId).end();
    }

    @Override
    public void serverSelfFlags(long nanos, int flags) {
        record(TraceFormat.SERVER_SELF_FLAGS, nanos).i16(flags).end();
    }

    @Override
    public void clientUseRotation(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        record(TraceFormat.CLIENT_USE_ROTATION, nanos).f64(x).f64(y).f64(z).f32(yaw).f32(pitch).bool(onGround).end();
    }

    @Override
    public void clientTickEnd(long nanos) {
        record(TraceFormat.CLIENT_TICK_END, nanos).end();
    }

    @Override
    public void socketSample(long nanos, long readNanos, int peer, long writtenNanos, long inOrderSince, int rttMicros,
                             int queuedBytes) {
        record(TraceFormat.SOCKET_SAMPLE, nanos).i64(readNanos).i8(peer).i64(writtenNanos).i64(inOrderSince)
                .i32(rttMicros).i32(queuedBytes).end();
    }

    @Override
    public void serverTransactionWaits(long nanos) {
        record(TraceFormat.SERVER_TRANSACTION_WAITS, nanos).end();
    }

    @Override
    public void clientInput(long nanos, int flags) {
        record(TraceFormat.CLIENT_INPUT, nanos).i16(flags).end();
    }

    @Override
    public void clientTickDone(long nanos) {
        record(TraceFormat.CLIENT_TICK_DONE, nanos).end();
    }

    @Override
    public void clientViaSettings(long nanos, int settings) {
        record(TraceFormat.CLIENT_VIA_SETTINGS, nanos).i32(settings).end();
    }

    @Override
    public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
            double newDiameter, long lerpMillis, int worldSize) {
        record(TraceFormat.SERVER_WORLD_BORDER, nanos).i8(action).f64(centerX).f64(centerZ).f64(oldDiameter)
                .f64(newDiameter).i64(lerpMillis).i32(worldSize).end();
    }

    @Override
    public void serverEntityFlags(long nanos, int entityId, int flags) {
        record(TraceFormat.SERVER_ENTITY_FLAGS, nanos).i32(entityId).i16(flags).end();
    }

    @Override
    public void serverFishSignal(long nanos, int kind, int hookId, int b, int c, int d) {
        record(TraceFormat.SERVER_FISH_SIGNAL, nanos).i8(kind).i32(hookId).i32(b).i32(c).i32(d).end();
    }

    @Override
    public void clientRawFields(long nanos, int kind, int a, int b, int c, int d, int e) {
        record(TraceFormat.CLIENT_RAW_FIELDS, nanos).i8(kind).i32(a).i32(b).i32(c).i32(d).i32(e).end();
    }

    @Override
    public void clientClickAction(long nanos, int actionNumber) {
        record(TraceFormat.CLIENT_CLICK_ACTION, nanos).i16(actionNumber).end();
    }

    @Override
    public void clientClickedItem(long nanos, int itemId) {
        record(TraceFormat.CLIENT_CLICKED_ITEM, nanos).i16(itemId).end();
    }

    @Override
    public void statusPing(long nanos, long rttNanos, long ageNanos) {
        record(TraceFormat.STATUS_PING, nanos).i64(rttNanos).i64(ageNanos).end();
    }

    @Override
    public void clientAbilities(long nanos, int flags) {
        record(TraceFormat.CLIENT_ABILITIES, nanos).i8(flags).end();
    }

    @Override
    public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
        TraceRecord r = record(TraceFormat.CLIENT_INTERACT_ENTITY, nanos).i32(entityId).i8(at ? 1 : 0);
        if (at) {
            r.f32(x).f32(y).f32(z);
        }
        r.end();
    }

    @Override
    public void serverHealth(long nanos, float health, int food) {
        record(TraceFormat.SERVER_HEALTH, nanos).f32(health).i8(Math.max(0, Math.min(255, food))).end();
    }

    @Override
    public void serverGameMode(long nanos, int gameMode) {
        record(TraceFormat.SERVER_GAME_MODE, nanos).i8(gameMode).end();
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        record(TraceFormat.SERVER_JOIN_GAME, nanos).i32(selfEntityId).end();
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        record(TraceFormat.SERVER_ATTACH_ENTITY, nanos).i32(entityId).i32(vehicleId).end();
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
        record(TraceFormat.SERVER_CAMERA, nanos).i32(entityId).end();
    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
        record(TraceFormat.SERVER_ENTITY_VELOCITY, nanos).i32(entityId).i16(velX).i16(velY).i16(velZ).end();
    }

    @Override
    public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        record(TraceFormat.TRACE_SELF_STATE, nanos).f64(x).f64(y).f64(z).f32(yaw).f32(pitch).bool(onGround).end();
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
        record(TraceFormat.SERVER_EXPLOSION, nanos).f32(motionX).f32(motionY).f32(motionZ).end();
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        record(TraceFormat.SERVER_ENTITY_EFFECT, nanos).i32(entityId).i8(effectId).i8(amplifier).end();
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        record(TraceFormat.SERVER_REMOVE_ENTITY_EFFECT, nanos).i32(entityId).i8(effectId).end();
    }

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        record(TraceFormat.CLIENT_HELD_ITEM_CHANGE, nanos).i8(slot).end();
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
        record(TraceFormat.CLIENT_WINDOW_CLICK, nanos).i8(windowId).i16(slot).i8(button).i8(mode).end();
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        record(TraceFormat.CLIENT_CLOSE_WINDOW, nanos).i8(windowId).end();
    }

    @Override
    public void clientStatus(long nanos, int action) {
        record(TraceFormat.CLIENT_STATUS, nanos).i8(action).end();
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
        record(TraceFormat.SERVER_OPEN_WINDOW, nanos).i8(windowId).end();
    }

    @Override
    public void serverCloseWindow(long nanos, int windowId) {
        record(TraceFormat.SERVER_CLOSE_WINDOW, nanos).i8(windowId).end();
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
        record(TraceFormat.SERVER_HELD_ITEM_CHANGE, nanos).i8(slot).end();
    }

    @Override
    public void traceItemUse(long nanos, int kind) {
        record(TraceFormat.TRACE_ITEM_USE, nanos).i8(kind).end();
    }

    @Override
    public void serverSetSlot(long nanos, int windowId, int slot) {
        record(TraceFormat.SERVER_SET_SLOT, nanos).i8(windowId).i16(slot).end();
    }

    @Override
    public void serverSlotItem(long nanos, int windowId, int slot, int item) {
        record(TraceFormat.SERVER_SLOT_ITEM, nanos).i8(windowId).i16(slot).i32(item).end();
    }

    @Override
    public void serverWindowKind(long nanos, boolean menu) {
        record(TraceFormat.SERVER_WINDOW_KIND, nanos).i8(menu ? 1 : 0).end();
    }

    @Override
    public void serverChestSlots(long nanos, int slots) {
        record(TraceFormat.SERVER_CHEST_SLOTS, nanos).i8(slots).end();
    }

    @Override
    public void serverSlimeSize(long nanos, int entityId, int size) {
        record(TraceFormat.SERVER_SLIME_SIZE, nanos).i32(entityId).i8(size).end();
    }

    @Override
    public void serverMobBaby(long nanos, int entityId, boolean baby) {
        record(TraceFormat.SERVER_MOB_BABY, nanos).i32(entityId).i8(baby ? 1 : 0).end();
    }

    @Override
    public void serverEntityLook(long nanos, int entityId, int yaw, int pitch) {
        record(TraceFormat.SERVER_ENTITY_LOOK, nanos).i32(entityId).i8(yaw).i8(pitch).end();
    }

    @Override
    public void serverEntityCue(long nanos, int entityId, int cue) {
        record(TraceFormat.SERVER_ENTITY_CUE, nanos).i32(entityId).i8(cue).end();
    }

    @Override
    public void serverEntityBody(long nanos, int entityId, double x, double y, double z, double halfWidth,
                                 double height) {
        record(TraceFormat.SERVER_ENTITY_BODY, nanos).i32(entityId).f64(x).f64(y).f64(z).f32((float) halfWidth)
                .f32((float) height).end();
    }

    @Override
    public void serverEntityPushes(long nanos, int entityId) {
        record(TraceFormat.SERVER_ENTITY_PUSHES, nanos).i32(entityId).end();
    }

    @Override
    public void serverEntityBoat(long nanos, int entityId, double halfWidth) {
        record(TraceFormat.SERVER_ENTITY_BOAT, nanos).i32(entityId).f32((float) halfWidth).end();
    }

    @Override
    public void serverBlockBait(long nanos, int action, int x, int y, int z, int state) {
        record(TraceFormat.SERVER_BLOCK_BAIT, nanos).i8(action).i32(x).i16(y).i32(z).i16(state).end();
    }

    @Override
    public void serverOreBait(long nanos, int action, int place, int x, int y, int z) {
        record(TraceFormat.SERVER_ORE_BAIT, nanos).i8(action).i8(place).i32(x).i16(y).i32(z).end();
    }

    @Override
    public void serverOwnMotion(long nanos, boolean adds, double x, double y, double z) {
        record(TraceFormat.SERVER_OWN_MOTION, nanos).i8(adds ? 1 : 0).f64(x).f64(y).f64(z).end();
    }

    @Override
    public void serverRocket(long nanos, int entityId) {
        record(TraceFormat.SERVER_ROCKET, nanos).i32(entityId).end();
    }

    @Override
    public void serverSelfUse(long nanos, int flags) {
        record(TraceFormat.SERVER_SELF_USE, nanos).i8(flags).end();
    }

    @Override
    public void serverDecoy(long nanos, int action, int decoyId, int realId, int value) {
        record(TraceFormat.SERVER_DECOY, nanos).i8(action).i32(decoyId).i32(realId).i32(value).end();
    }

    @Override
    public void serverSlotKnockback(long nanos, int slot) {
        record(TraceFormat.SERVER_SLOT_KNOCKBACK, nanos).i8(slot).end();
    }

    @Override
    public void clientUsedStack(long nanos, int item) {
        record(TraceFormat.CLIENT_USED_STACK, nanos).i32(item).end();
    }

    @Override
    public void serverViaAttackSpeed(long nanos, float speed) {
        record(TraceFormat.SERVER_VIA_ATTACK_SPEED, nanos).f32(speed).end();
    }

    @Override
    public void serverWindowItems(long nanos, int windowId) {
        record(TraceFormat.SERVER_WINDOW_ITEMS, nanos).i8(windowId).end();
    }

    @Override
    public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
        record(TraceFormat.DIG_TARGET, nanos).i32(x).i32(y).i32(z).i16(blockId).i16(itemId).i16(efficiency).end();
    }

    @Override
    public void digSpeed(long nanos, int block, float speed, float hardness, int flags) {
        record(TraceFormat.DIG_SPEED, nanos).i32(block).f32(speed).f32(hardness).i8(flags).end();
    }

    @Override
    public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        record(TraceFormat.PLACE_TARGET, nanos).i32(x).i32(y).i32(z).i8(cursorX).i8(cursorY).i8(cursorZ).end();
    }

    @Override
    public void traceBlock(long nanos, int x, int y, int z, int state) {
        record(TraceFormat.TRACE_BLOCK, nanos).i32(x).i16(y).i32(z).i16(state).end();
    }

    @Override
    public void traceBlockState(long nanos, int state, double[] boxes, double[] outline, float friction, float speed,
                                float jump, int fluid, int traits) {
        record(TraceFormat.TRACE_BLOCK_STATE, nanos).i16(state).boxes(boxes).boxes(outline).f32(friction).f32(speed)
                .f32(jump).i8(fluid).i32(traits).end();
    }

    @Override
    public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
        record(TraceFormat.TRACE_CHUNK, nanos).i8(kind).i32(chunkX).i32(chunkZ).end();
    }

    @Override
    public void traceEntityView(long nanos, int entityId, double minX, double minY, double minZ, double maxX,
                                double maxY, double maxZ) {
        record(TraceFormat.TRACE_ENTITY_VIEW, nanos).i32(entityId).f64(minX).f64(minY).f64(minZ).f64(maxX).f64(maxY)
                .f64(maxZ).end();
    }

    @Override
    public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
        record(TraceFormat.TRACE_SCAN, nanos).bool(reset).i32(x0).i16(y0).i32(z0).i32(x1).i16(y1).i32(z1).end();
    }

    @Override
    public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
        record(TraceFormat.SERVER_ABILITIES, nanos).i8(flags).f32(flySpeed).f32(walkSpeed).end();
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                    int[] operations) {
        TraceRecord r = record(TraceFormat.SERVER_MOVEMENT_SPEED, nanos).f64(base).i16(amounts.length);
        for (int i = 0; i < amounts.length; i++) {
            r.i64(uuidMost[i]).i64(uuidLeast[i]).f64(amounts[i]).i8(operations[i]);
        }
        r.end();
    }

    @Override
    public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude, int pingMillis,
                          String detail) {
        String d = detail == null ? "" : flagDetail(detail);
        record(TraceFormat.TRACE_FLAG, nanos).utf(check).bool(confirmed).i32(count).f32(magnitude).i32(pingMillis)
                .utf(d.length() > MAX_FLAG_DETAIL ? d.substring(0, MAX_FLAG_DETAIL) : d).end();
    }
}
