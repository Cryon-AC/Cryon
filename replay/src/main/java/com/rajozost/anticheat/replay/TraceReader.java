package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/** Reads a {@link TraceFormat} stream and replays it into a {@link ConnectionEvents} sink. */
public final class TraceReader {

    private final DataInputStream in;
    private final String playerName;
    private final UUID uuid;
    private final String comment;

    public TraceReader(InputStream stream) throws IOException {
        this.in = new DataInputStream(stream);
        if (in.readInt() != TraceFormat.MAGIC) {
            throw new IOException("not an anti-cheat trace");
        }
        short version = in.readShort();
        if (version != TraceFormat.VERSION) {
            throw new IOException("unsupported trace version " + version);
        }
        playerName = in.readUTF();
        uuid = new UUID(in.readLong(), in.readLong());
        comment = in.readUTF();
    }

    public String playerName() {
        return playerName;
    }

    public UUID uuid() {
        return uuid;
    }

    public String comment() {
        return comment;
    }

    /** Replays every record. A truncated trace (no end marker) replays up to the last complete record. */
    public long replay(ConnectionEvents sink) throws IOException {
        long records = 0;
        while (true) {
            byte type;
            long nanos;
            try {
                type = in.readByte();
                if (type == TraceFormat.TYPE_END) {
                    return records;
                }
                nanos = in.readLong();
                dispatch(type, nanos, sink);
            } catch (EOFException e) {
                return records;
            }
            records++;
        }
    }

    /** Header of the next record, read by {@link #peekNanos}; -1 when none is buffered. */
    private int nextType = -1;
    private long nextNanos;
    private boolean ended;

    /**
     * Time of the next record, without replaying it ({@link Long#MAX_VALUE} at the end), so a caller can feed many traces
     * side by side, one server tick at a time. Do not mix with {@link #replay}.
     */
    public long peekNanos() throws IOException {
        if (nextType < 0 && !ended) {
            try {
                byte type = in.readByte();
                if (type == TraceFormat.TYPE_END) {
                    ended = true;
                } else {
                    nextNanos = in.readLong();
                    nextType = type & 0xFF;
                }
            } catch (EOFException e) {
                ended = true;
            }
        }
        return ended ? Long.MAX_VALUE : nextNanos;
    }

    /** Replays the next record into {@code sink}; false at the end (also after a truncated last record). */
    public boolean step(ConnectionEvents sink) throws IOException {
        if (peekNanos() == Long.MAX_VALUE) {
            return false;
        }
        byte type = (byte) nextType;
        nextType = -1;
        try {
            dispatch(type, nextNanos, sink);
        } catch (EOFException e) {
            ended = true;
            return false;
        }
        return true;
    }

    /** What the server tells the client about its own player and what moves it. */
    private void ownPlayer(byte type, long nanos, ConnectionEvents sink) throws IOException {
        switch (type) {
            case TraceFormat.SERVER_OWN_MOTION:
                sink.serverOwnMotion(nanos, in.readBoolean(), in.readDouble(), in.readDouble(), in.readDouble());
                break;
            case TraceFormat.SERVER_ROCKET:
                sink.serverRocket(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_SELF_USE:
                sink.serverSelfUse(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_ENTITY_VELOCITY:
                sink.serverEntityVelocity(nanos, in.readInt(), in.readShort(), in.readShort(), in.readShort());
                break;
            case TraceFormat.SERVER_EXPLOSION:
                sink.serverExplosion(nanos, in.readFloat(), in.readFloat(), in.readFloat());
                break;
            case TraceFormat.SERVER_ENTITY_EFFECT:
                sink.serverEntityEffect(nanos, in.readInt(), in.readUnsignedByte(), in.readByte());
                break;
            case TraceFormat.SERVER_REMOVE_ENTITY_EFFECT:
                sink.serverRemoveEntityEffect(nanos, in.readInt(), in.readUnsignedByte());
                break;
            default:
                throw new IOException("unknown record type " + type);
        }
    }

    private void dispatch(byte type, long nanos, ConnectionEvents sink) throws IOException {
        switch (type) {
            case TraceFormat.CLIENT_FLYING: {
                int flags = in.readUnsignedByte();
                boolean hasPos = (flags & 1) != 0;
                boolean hasLook = (flags & 2) != 0;
                double x = hasPos ? in.readDouble() : 0.0D;
                double y = hasPos ? in.readDouble() : 0.0D;
                double z = hasPos ? in.readDouble() : 0.0D;
                float yaw = hasLook ? in.readFloat() : 0.0F;
                float pitch = hasLook ? in.readFloat() : 0.0F;
                sink.clientFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, (flags & 4) != 0);
                break;
            }
            case TraceFormat.CLIENT_ATTACK:
                sink.clientAttack(nanos, in.readInt());
                break;
            case TraceFormat.CLIENT_SWING:
                sink.clientSwing(nanos);
                break;
            case TraceFormat.CLIENT_DIGGING:
                sink.clientDigging(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.CLIENT_BLOCK_PLACE:
                sink.clientBlockPlace(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.CLIENT_ENTITY_ACTION:
                sink.clientEntityAction(nanos, in.readInt());
                break;
            case TraceFormat.CLIENT_TRANSACTION:
                sink.clientTransaction(nanos, in.readInt(), in.readShort(), in.readBoolean());
                break;
            case TraceFormat.CLIENT_KEEP_ALIVE:
                sink.clientKeepAlive(nanos, in.readLong());
                break;
            case TraceFormat.SERVER_TRANSACTION:
                sink.serverTransaction(nanos, in.readInt(), in.readShort(), in.readBoolean());
                break;
            case TraceFormat.SERVER_KEEP_ALIVE:
                sink.serverKeepAlive(nanos, in.readLong());
                break;
            case TraceFormat.SERVER_SPAWN_PLAYER:
                sink.serverSpawnPlayer(nanos, in.readInt(), in.readInt(), in.readInt(), in.readInt());
                break;
            case TraceFormat.SERVER_ENTITY_RELATIVE_MOVE:
                sink.serverEntityRelativeMove(nanos, in.readInt(), in.readByte(), in.readByte(), in.readByte(),
                        in.readBoolean());
                break;
            case TraceFormat.SERVER_ENTITY_ROTATION:
                sink.serverEntityRotation(nanos, in.readInt(), in.readBoolean());
                break;
            case TraceFormat.SERVER_ENTITY_TELEPORT:
                sink.serverEntityTeleport(nanos, in.readInt(), in.readInt(), in.readInt(), in.readInt(),
                        in.readBoolean());
                break;
            case TraceFormat.SERVER_DESTROY_ENTITIES: {
                int[] ids = new int[in.readInt()];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = in.readInt();
                }
                sink.serverDestroyEntities(nanos, ids);
                break;
            }
            case TraceFormat.SERVER_ENTITY_SPAWN:
                sink.serverEntitySpawn(nanos, in.readInt(), in.readInt(), in.readDouble(), in.readDouble(),
                        in.readDouble());
                break;
            case TraceFormat.SERVER_ENTITY_STEP:
                sink.serverEntityStep(nanos, in.readInt(), in.readByte(), in.readBoolean());
                break;
            case TraceFormat.SERVER_ENTITY_DELTA:
                sink.serverEntityDelta(nanos, in.readInt(), in.readShort(), in.readShort(), in.readShort(),
                        in.readBoolean());
                break;
            case TraceFormat.SERVER_ENTITY_POSITION:
                sink.serverEntityPosition(nanos, in.readInt(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readBoolean(), in.readBoolean());
                break;
            case TraceFormat.SERVER_ENTITY_POSE:
                sink.serverEntityPose(nanos, in.readInt(), in.readByte());
                break;
            case TraceFormat.SERVER_ENTITY_ATTRIBUTE:
                sink.serverEntityAttribute(nanos, in.readInt(), in.readByte(), in.readDouble());
                break;
            case TraceFormat.SERVER_PLAYER_POS_LOOK:
                sink.serverPlayerPosLook(nanos, in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readFloat(), in.readFloat(), in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_TELEPORT:
                sink.serverTeleport(nanos, in.readInt(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readDouble(), in.readDouble(), in.readDouble(), in.readFloat(), in.readFloat(), in.readInt());
                break;
            case TraceFormat.SERVER_ROTATION:
                sink.serverRotation(nanos, in.readFloat(), in.readFloat(), in.readUnsignedByte());
                break;
            case TraceFormat.CLIENT_TELEPORT_CONFIRM:
                sink.clientTeleportConfirm(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_TICK_RATE:
                sink.serverTickRate(nanos, in.readFloat(), in.readBoolean());
                break;
            case TraceFormat.SERVER_TICK_STEPS:
                sink.serverTickSteps(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_RESPAWN_KEEPS:
                sink.serverRespawnKeeps(nanos, in.readByte());
                break;
            case TraceFormat.SERVER_RESPAWN:
                sink.serverRespawn(nanos);
                break;
            case TraceFormat.SERVER_SELF_DEATH:
                sink.serverSelfDeath(nanos);
                break;
            case TraceFormat.CLIENT_RIDING_JUMP:
                sink.clientRidingJump(nanos, in.readInt());
                break;
            case TraceFormat.CLIENT_STEER_VEHICLE: {
                float strafe = in.readFloat();
                float forward = in.readFloat();
                int flags = in.readUnsignedByte();
                sink.clientSteerVehicle(nanos, strafe, forward, (flags & 1) != 0, (flags & 2) != 0);
                break;
            }
            case TraceFormat.CLIENT_ABILITIES:
                sink.clientAbilities(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.STATUS_PING:
                sink.statusPing(nanos, in.readLong(), in.readLong());
                break;
            case TraceFormat.JOIN_PING:
                sink.joinPing(nanos, in.readLong());
                break;
            case TraceFormat.TRACE_FLAG:
                sink.traceFlag(nanos, in.readUTF(), in.readBoolean(), in.readInt(), in.readFloat(), in.readInt(),
                        in.readUTF());
                break;
            case TraceFormat.CLIENT_VERSION:
                sink.clientVersion(nanos, in.readShort());
                break;
            case TraceFormat.SERVER_VERSION:
                sink.serverVersion(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_SPAWN_MOB:
                sink.serverSpawnMob(nanos, in.readInt(), in.readShort(), in.readInt(), in.readInt(), in.readInt());
                break;
            case TraceFormat.CLIENT_CLICK_POINT:
                sink.clientClickPoint(nanos, in.readBoolean(), in.readInt(), in.readInt(), in.readInt(),
                        in.readUnsignedByte(), in.readFloat(), in.readFloat(), in.readFloat());
                break;
            case TraceFormat.CLIENT_BLOCK_SEQUENCE:
                sink.clientBlockSequence(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_TOTEM_POP:
                sink.serverTotemPop(nanos);
                break;
            case TraceFormat.CLIENT_OFFHAND:
                sink.clientOffhand(nanos, in.readByte(), in.readShort(), in.readByte(), in.readInt(), in.readInt(),
                        in.readInt(), in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_SPAWN_OBJECT:
                sink.serverSpawnObject(nanos, in.readInt(), in.readByte(), in.readInt(), in.readInt(), in.readInt(),
                        in.readShort(), in.readShort(), in.readShort());
                break;
            case TraceFormat.SERVER_SPAWN_HANGING:
                sink.serverSpawnHanging(nanos, in.readInt(), in.readByte(), in.readByte(), in.readInt(), in.readShort(),
                        in.readInt(), in.readByte());
                break;
            case TraceFormat.TRACE_USED_ITEM:
                sink.traceUsedItem(nanos, in.readShort(), in.readShort());
                break;
            case TraceFormat.CLIENT_HIDDEN_ATTACK:
                sink.clientHiddenAttack(nanos, in.readInt());
                break;
            case TraceFormat.CLIENT_USE_ROTATION:
                sink.clientUseRotation(nanos, in.readDouble(), in.readDouble(), in.readDouble(), in.readFloat(),
                        in.readFloat(), in.readBoolean());
                break;
            case TraceFormat.SOCKET_SAMPLE:
                sink.socketSample(nanos, in.readLong(), in.readByte(), in.readLong(), in.readLong(), in.readInt(),
                        in.readInt());
                break;
            case TraceFormat.CLIENT_TICK_END:
                sink.clientTickEnd(nanos);
                break;
            case TraceFormat.CLIENT_INPUT:
                sink.clientInput(nanos, in.readShort());
                break;
            case TraceFormat.CLIENT_TICK_DONE:
                sink.clientTickDone(nanos);
                break;
            case TraceFormat.CLIENT_VIA_SETTINGS:
                sink.clientViaSettings(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_WORLD_BORDER:
                sink.serverWorldBorder(nanos, in.readUnsignedByte(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readDouble(), in.readLong(), in.readInt());
                break;
            case TraceFormat.SERVER_ENTITY_FLAGS:
                sink.serverEntityFlags(nanos, in.readInt(), in.readShort());
                break;
            case TraceFormat.SERVER_FISH_SIGNAL:
                sink.serverFishSignal(nanos, in.readByte(), in.readInt(), in.readInt(), in.readInt(), in.readInt());
                break;
            case TraceFormat.CLIENT_RAW_FIELDS:
                sink.clientRawFields(nanos, in.readByte(), in.readInt(), in.readInt(), in.readInt(), in.readInt(),
                        in.readInt());
                break;
            case TraceFormat.CLIENT_CLICK_ACTION:
                sink.clientClickAction(nanos, in.readShort());
                break;
            case TraceFormat.CLIENT_CLICKED_ITEM:
                sink.clientClickedItem(nanos, in.readShort());
                break;
            case TraceFormat.CLIENT_INTERACT_ENTITY: {
                int entityId = in.readInt();
                if (in.readUnsignedByte() != 0) {
                    float x = in.readFloat();
                    float y = in.readFloat();
                    float z = in.readFloat();
                    sink.clientInteractEntity(nanos, entityId, true, x, y, z);
                } else {
                    sink.clientInteractEntity(nanos, entityId, false, Float.NaN, Float.NaN, Float.NaN);
                }
                break;
            }
            case TraceFormat.SERVER_SELF_FLAGS:
                sink.serverSelfFlags(nanos, in.readShort());
                break;
            case TraceFormat.SERVER_HEALTH:
                sink.serverHealth(nanos, in.readFloat(), in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_ABILITIES:
                sink.serverAbilities(nanos, in.readUnsignedByte(), in.readFloat(), in.readFloat());
                break;
            case TraceFormat.SERVER_FISH_BITE:
                sink.serverFishBite(nanos);
                break;
            case TraceFormat.SERVER_GAME_MODE:
                sink.serverGameMode(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_JOIN_GAME:
                sink.serverJoinGame(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_ATTACH_ENTITY:
                sink.serverAttachEntity(nanos, in.readInt(), in.readInt());
                break;
            case TraceFormat.SERVER_CAMERA:
                sink.serverCamera(nanos, in.readInt());
                break;
            case TraceFormat.TRACE_SELF_STATE:
                sink.traceSelfState(nanos, in.readDouble(), in.readDouble(), in.readDouble(), in.readFloat(),
                        in.readFloat(), in.readBoolean());
                break;
            case TraceFormat.CLIENT_HELD_ITEM_CHANGE:
                sink.clientHeldItemChange(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.CLIENT_WINDOW_CLICK:
                sink.clientWindowClick(nanos, in.readUnsignedByte(), in.readShort(), in.readUnsignedByte(), in.readUnsignedByte());
                break;
            case TraceFormat.CLIENT_CLOSE_WINDOW:
                sink.clientCloseWindow(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.CLIENT_STATUS:
                sink.clientStatus(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_OPEN_WINDOW:
                sink.serverOpenWindow(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_CLOSE_WINDOW:
                sink.serverCloseWindow(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_HELD_ITEM_CHANGE:
                sink.serverHeldItemChange(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.TRACE_ITEM_USE:
                sink.traceItemUse(nanos, in.readByte());
                break;
            case TraceFormat.SERVER_SET_SLOT:
                // Signed: the cursor is window -1.
                sink.serverSetSlot(nanos, in.readByte(), in.readShort());
                break;
            case TraceFormat.SERVER_WINDOW_ITEMS:
                sink.serverWindowItems(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_SLOT_ITEM:
                sink.serverSlotItem(nanos, in.readByte(), in.readShort(), in.readInt());
                break;
            case TraceFormat.SERVER_CHEST_SLOTS:
                sink.serverChestSlots(nanos, in.readByte());
                break;
            case TraceFormat.SERVER_SLIME_SIZE:
                sink.serverSlimeSize(nanos, in.readInt(), in.readByte());
                break;
            case TraceFormat.SERVER_MOB_BABY:
                sink.serverMobBaby(nanos, in.readInt(), in.readBoolean());
                break;
            case TraceFormat.SERVER_ENTITY_LOOK:
                sink.serverEntityLook(nanos, in.readInt(), in.readByte(), in.readByte());
                break;
            case TraceFormat.SERVER_ENTITY_CUE:
                sink.serverEntityCue(nanos, in.readInt(), in.readByte());
                break;
            case TraceFormat.SERVER_DECOY:
                sink.serverDecoy(nanos, in.readByte(), in.readInt(), in.readInt(), in.readInt());
                break;
            case TraceFormat.SERVER_ENTITY_BODY:
                sink.serverEntityBody(nanos, in.readInt(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readFloat(), in.readFloat());
                break;
            case TraceFormat.DIG_SPEED:
                sink.digSpeed(nanos, in.readInt(), in.readFloat(), in.readFloat(), in.readByte());
                break;
            case TraceFormat.SERVER_BLOCK_BAIT:
                sink.serverBlockBait(nanos, in.readByte(), in.readInt(), in.readShort(), in.readInt(),
                        in.readUnsignedShort());
                break;
            case TraceFormat.SERVER_SLOT_KNOCKBACK:
                sink.serverSlotKnockback(nanos, in.readByte());
                break;
            case TraceFormat.CLIENT_USED_STACK:
                sink.clientUsedStack(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_VIA_ATTACK_SPEED:
                sink.serverViaAttackSpeed(nanos, in.readFloat());
                break;
            case TraceFormat.DIG_TARGET:
                sink.digTarget(nanos, in.readInt(), in.readInt(), in.readInt(), in.readShort(), in.readShort(),
                        in.readShort());
                break;
            case TraceFormat.PLACE_TARGET:
                sink.placeTarget(nanos, in.readInt(), in.readInt(), in.readInt(), in.readUnsignedByte(),
                        in.readUnsignedByte(), in.readUnsignedByte());
                break;
            case TraceFormat.TRACE_BLOCK:
                sink.traceBlock(nanos, in.readInt(), in.readShort(), in.readInt(), in.readUnsignedShort());
                break;
            case TraceFormat.TRACE_CHUNK:
                sink.traceChunk(nanos, in.readUnsignedByte(), in.readInt(), in.readInt());
                break;
            case TraceFormat.TRACE_SCAN:
                sink.traceScan(nanos, in.readBoolean(), in.readInt(), in.readShort(), in.readInt(), in.readInt(), in.readShort(),
                        in.readInt());
                break;
            case TraceFormat.TRACE_ENTITY_VIEW:
                sink.traceEntityView(nanos, in.readInt(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readDouble(), in.readDouble(), in.readDouble());
                break;
            case TraceFormat.SERVER_MOVEMENT_SPEED: {
                double base = in.readDouble();
                int n = in.readUnsignedShort();
                long[] most = new long[n];
                long[] least = new long[n];
                double[] amounts = new double[n];
                int[] ops = new int[n];
                for (int i = 0; i < n; i++) {
                    most[i] = in.readLong();
                    least[i] = in.readLong();
                    amounts[i] = in.readDouble();
                    ops[i] = in.readUnsignedByte();
                }
                sink.serverMovementSpeed(nanos, base, most, least, amounts, ops);
                break;
            }
            default:
                ownPlayer(type, nanos, sink);
        }
    }
}
