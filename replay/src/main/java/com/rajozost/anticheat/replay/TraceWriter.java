package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.UUID;

/**
 * Records {@link ConnectionEvents} into the {@link TraceFormat}. Not thread-safe; call it from the connection thread
 * (typically chained in front of the player's context) and let the stream do buffering.
 */
public final class TraceWriter implements ConnectionEvents, Closeable {

    private final DataOutputStream out;
    /** Words replaced by {@link #SCRUBBED} in flag details (see {@link #scrub}); empty by default. */
    private String[] scrub = new String[0];

    public TraceWriter(OutputStream stream, String playerName, UUID uuid, String comment) throws IOException {
        this.out = new DataOutputStream(stream);
        writeHeader(out, playerName, uuid, comment);
    }

    private TraceWriter(OutputStream stream) {
        this.out = new DataOutputStream(stream);
    }

    /** Records only, no header and no end marker on {@link #close()}: a piece of a trace ({@link ReplayRecorder}). */
    public static TraceWriter body(OutputStream stream) {
        return new TraceWriter(stream);
    }

    /** Replacement for scrubbed words. */
    public static final String SCRUBBED = "player";

    /**
     * Flag details written from now on have every case-insensitive occurrence of these words (names, at least
     * 3 characters) replaced by {@link #SCRUBBED}: a pseudonymized copy carries no real name.
     */
    public TraceWriter scrub(String... words) {
        java.util.List<String> keep = new java.util.ArrayList<>();
        for (String w : words) {
            if (w != null && w.length() >= 3) {
                keep.add(w);
            }
        }
        this.scrub = keep.toArray(new String[0]);
        return this;
    }

    static String scrub(String text, String[] words) {
        String out = text;
        for (String w : words) {
            out = out.replaceAll("(?i)" + java.util.regex.Pattern.quote(w), SCRUBBED);
        }
        return out;
    }

    /** The {@link TraceFormat} header. */
    public static void writeHeader(DataOutputStream out, String playerName, UUID uuid, String comment)
            throws IOException {
        out.writeInt(TraceFormat.MAGIC);
        out.writeShort(TraceFormat.VERSION);
        out.writeUTF(playerName);
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
        out.writeUTF(comment == null ? "" : comment);
    }

    private void head(byte type, long nanos) throws IOException {
        out.writeByte(type);
        out.writeLong(nanos);
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                             boolean hasLook, float yaw, float pitch, boolean onGround) {
        try {
            head(TraceFormat.CLIENT_FLYING, nanos);
            out.writeByte((hasPos ? 1 : 0) | (hasLook ? 2 : 0) | (onGround ? 4 : 0));
            if (hasPos) {
                out.writeDouble(x);
                out.writeDouble(y);
                out.writeDouble(z);
            }
            if (hasLook) {
                out.writeFloat(yaw);
                out.writeFloat(pitch);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        try {
            head(TraceFormat.CLIENT_ATTACK, nanos);
            out.writeInt(entityId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientSwing(long nanos) {
        try {
            head(TraceFormat.CLIENT_SWING, nanos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientDigging(long nanos, int action) {
        try {
            head(TraceFormat.CLIENT_DIGGING, nanos);
            out.writeByte(action);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        try {
            head(TraceFormat.CLIENT_BLOCK_PLACE, nanos);
            out.writeByte(face);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        try {
            head(TraceFormat.CLIENT_ENTITY_ACTION, nanos);
            out.writeInt(action);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        try {
            head(TraceFormat.CLIENT_TRANSACTION, nanos);
            out.writeInt(windowId);
            out.writeShort(actionId);
            out.writeBoolean(accepted);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        try {
            head(TraceFormat.CLIENT_KEEP_ALIVE, nanos);
            out.writeLong(id);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        try {
            head(TraceFormat.SERVER_TRANSACTION, nanos);
            out.writeInt(windowId);
            out.writeShort(actionId);
            out.writeBoolean(accepted);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        try {
            head(TraceFormat.SERVER_KEEP_ALIVE, nanos);
            out.writeLong(id);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        try {
            head(TraceFormat.SERVER_SPAWN_PLAYER, nanos);
            out.writeInt(entityId);
            out.writeInt(fixedX);
            out.writeInt(fixedY);
            out.writeInt(fixedZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        try {
            head(TraceFormat.SERVER_ENTITY_RELATIVE_MOVE, nanos);
            out.writeInt(entityId);
            out.writeByte(deltaX);
            out.writeByte(deltaY);
            out.writeByte(deltaZ);
            out.writeBoolean(onGround);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityRotation(long nanos, int entityId, boolean onGround) {
        try {
            head(TraceFormat.SERVER_ENTITY_ROTATION, nanos);
            out.writeInt(entityId);
            out.writeBoolean(onGround);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        try {
            head(TraceFormat.SERVER_ENTITY_TELEPORT, nanos);
            out.writeInt(entityId);
            out.writeInt(fixedX);
            out.writeInt(fixedY);
            out.writeInt(fixedZ);
            out.writeBoolean(onGround);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
        try {
            head(TraceFormat.SERVER_ENTITY_SPAWN, nanos);
            out.writeInt(entityId);
            out.writeInt(type);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityBody(long nanos, int entityId, double x, double y, double z, double halfWidth,
                                 double height) {
        try {
            head(TraceFormat.SERVER_ENTITY_BODY, nanos);
            out.writeInt(entityId);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeFloat((float) halfWidth);
            out.writeFloat((float) height);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityDelta(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        try {
            head(TraceFormat.SERVER_ENTITY_DELTA, nanos);
            out.writeInt(entityId);
            out.writeShort(deltaX);
            out.writeShort(deltaY);
            out.writeShort(deltaZ);
            out.writeBoolean(onGround);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityPosition(long nanos, int entityId, double x, double y, double z, boolean base,
                                     boolean onGround) {
        try {
            head(TraceFormat.SERVER_ENTITY_POSITION, nanos);
            out.writeInt(entityId);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeBoolean(base);
            out.writeBoolean(onGround);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityPose(long nanos, int entityId, int pose) {
        try {
            head(TraceFormat.SERVER_ENTITY_POSE, nanos);
            out.writeInt(entityId);
            out.writeByte(pose);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityAttribute(long nanos, int entityId, int attribute, double value) {
        try {
            head(TraceFormat.SERVER_ENTITY_ATTRIBUTE, nanos);
            out.writeInt(entityId);
            out.writeByte(attribute);
            out.writeDouble(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        try {
            head(TraceFormat.SERVER_DESTROY_ENTITIES, nanos);
            out.writeInt(entityIds.length);
            for (int id : entityIds) {
                out.writeInt(id);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
        try {
            head(TraceFormat.SERVER_PLAYER_POS_LOOK, nanos);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeFloat(yaw);
            out.writeFloat(pitch);
            out.writeByte(relativeFlags);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverTeleport(long nanos, int id, double x, double y, double z, double vx, double vy, double vz,
                               float yaw, float pitch, int relativeFlags) {
        try {
            head(TraceFormat.SERVER_TELEPORT, nanos);
            out.writeInt(id);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeDouble(vx);
            out.writeDouble(vy);
            out.writeDouble(vz);
            out.writeFloat(yaw);
            out.writeFloat(pitch);
            out.writeInt(relativeFlags);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverRotation(long nanos, float yaw, float pitch, int flags) {
        try {
            head(TraceFormat.SERVER_ROTATION, nanos);
            out.writeFloat(yaw);
            out.writeFloat(pitch);
            out.writeByte(flags);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientTeleportConfirm(long nanos, int id) {
        try {
            head(TraceFormat.CLIENT_TELEPORT_CONFIRM, nanos);
            out.writeInt(id);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverTickRate(long nanos, float rate, boolean frozen) {
        try {
            head(TraceFormat.SERVER_TICK_RATE, nanos);
            out.writeFloat(rate);
            out.writeBoolean(frozen);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverTickSteps(long nanos, int steps) {
        try {
            head(TraceFormat.SERVER_TICK_STEPS, nanos);
            out.writeInt(steps);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverRespawnKeeps(long nanos, int kept) {
        try {
            head(TraceFormat.SERVER_RESPAWN_KEEPS, nanos);
            out.writeByte(kept);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverRespawn(long nanos) {
        try {
            head(TraceFormat.SERVER_RESPAWN, nanos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverSelfDeath(long nanos) {
        try {
            head(TraceFormat.SERVER_SELF_DEATH, nanos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverFishBite(long nanos) {
        try {
            head(TraceFormat.SERVER_FISH_BITE, nanos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientRidingJump(long nanos, int boost) {
        try {
            head(TraceFormat.CLIENT_RIDING_JUMP, nanos);
            out.writeInt(boost);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverVehicle(long nanos, int entityId, int kind, float width, float height, float speed,
                              double gravity) {
        try {
            head(TraceFormat.SERVER_VEHICLE, nanos);
            out.writeInt(entityId);
            out.writeByte(kind);
            out.writeFloat(width);
            out.writeFloat(height);
            out.writeFloat(speed);
            out.writeDouble(gravity);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        try {
            head(TraceFormat.CLIENT_VEHICLE_MOVE, nanos);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeFloat(yaw);
            out.writeFloat(pitch);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        try {
            head(TraceFormat.SERVER_VEHICLE_MOVE, nanos);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeFloat(yaw);
            out.writeFloat(pitch);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverVehicleMotion(long nanos, int entityId, double x, double y, double z) {
        try {
            head(TraceFormat.SERVER_VEHICLE_MOTION, nanos);
            out.writeInt(entityId);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        try {
            head(TraceFormat.CLIENT_STEER_VEHICLE, nanos);
            out.writeFloat(strafe);
            out.writeFloat(forward);
            out.writeByte((jump ? 1 : 0) | (unmount ? 2 : 0));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void joinPing(long nanos, long rttNanos) {
        try {
            head(TraceFormat.JOIN_PING, nanos);
            out.writeLong(rttNanos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientVersion(long nanos, int protocol) {
        try {
            head(TraceFormat.CLIENT_VERSION, nanos);
            out.writeShort(protocol);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverVersion(long nanos, int protocol) {
        try {
            head(TraceFormat.SERVER_VERSION, nanos);
            out.writeInt(protocol);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverSpawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
        try {
            head(TraceFormat.SERVER_SPAWN_MOB, nanos);
            out.writeInt(entityId);
            out.writeShort(type);
            out.writeInt(fixedX);
            out.writeInt(fixedY);
            out.writeInt(fixedZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
        try {
            head(TraceFormat.CLIENT_OFFHAND, nanos);
            out.writeByte(kind);
            out.writeShort(item);
            out.writeByte(use);
            out.writeInt(x);
            out.writeInt(y);
            out.writeInt(z);
            out.writeByte(face);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverSpawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX,
                                  int speedY, int speedZ) {
        try {
            head(TraceFormat.SERVER_SPAWN_OBJECT, nanos);
            out.writeInt(entityId);
            out.writeByte(type);
            out.writeInt(fixedX);
            out.writeInt(fixedY);
            out.writeInt(fixedZ);
            out.writeShort(speedX);
            out.writeShort(speedY);
            out.writeShort(speedZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientClickPoint(long nanos, boolean offHand, int x, int y, int z, int face, float cursorX,
                                 float cursorY, float cursorZ) {
        try {
            head(TraceFormat.CLIENT_CLICK_POINT, nanos);
            out.writeBoolean(offHand);
            out.writeInt(x);
            out.writeInt(y);
            out.writeInt(z);
            out.writeByte(face);
            out.writeFloat(cursorX);
            out.writeFloat(cursorY);
            out.writeFloat(cursorZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientBlockSequence(long nanos, int sequence) {
        try {
            head(TraceFormat.CLIENT_BLOCK_SEQUENCE, nanos);
            out.writeInt(sequence);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverTotemPop(long nanos) {
        try {
            head(TraceFormat.SERVER_TOTEM_POP, nanos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void traceUsedItem(long nanos, int itemId, int data) {
        try {
            head(TraceFormat.TRACE_USED_ITEM, nanos);
            out.writeShort(itemId);
            out.writeShort(data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientHiddenAttack(long nanos, int entityId) {
        try {
            head(TraceFormat.CLIENT_HIDDEN_ATTACK, nanos);
            out.writeInt(entityId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverSelfFlags(long nanos, int flags) {
        try {
            head(TraceFormat.SERVER_SELF_FLAGS, nanos);
            out.writeShort(flags);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverSelfUse(long nanos, int flags) {
        try {
            head(TraceFormat.SERVER_SELF_USE, nanos);
            out.writeByte(flags);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverOwnMotion(long nanos, boolean adds, double x, double y, double z) {
        try {
            head(TraceFormat.SERVER_OWN_MOTION, nanos);
            out.writeBoolean(adds);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientUseRotation(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        try {
            head(TraceFormat.CLIENT_USE_ROTATION, nanos);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeFloat(yaw);
            out.writeFloat(pitch);
            out.writeBoolean(onGround);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientTickEnd(long nanos) {
        try {
            head(TraceFormat.CLIENT_TICK_END, nanos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientInput(long nanos, int flags) {
        try {
            head(TraceFormat.CLIENT_INPUT, nanos);
            out.writeShort(flags);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientViaSettings(long nanos, int settings) {
        try {
            head(TraceFormat.CLIENT_VIA_SETTINGS, nanos);
            out.writeInt(settings);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
            double newDiameter, long lerpMillis, int worldSize) {
        try {
            head(TraceFormat.SERVER_WORLD_BORDER, nanos);
            out.writeByte(action);
            out.writeDouble(centerX);
            out.writeDouble(centerZ);
            out.writeDouble(oldDiameter);
            out.writeDouble(newDiameter);
            out.writeLong(lerpMillis);
            out.writeInt(worldSize);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityFlags(long nanos, int entityId, int flags) {
        try {
            head(TraceFormat.SERVER_ENTITY_FLAGS, nanos);
            out.writeInt(entityId);
            out.writeShort(flags);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverFishSignal(long nanos, int kind, int hookId, int b, int c, int d) {
        try {
            head(TraceFormat.SERVER_FISH_SIGNAL, nanos);
            out.writeByte(kind);
            out.writeInt(hookId);
            out.writeInt(b);
            out.writeInt(c);
            out.writeInt(d);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientRawFields(long nanos, int kind, int a, int b, int c, int d, int e) {
        try {
            head(TraceFormat.CLIENT_RAW_FIELDS, nanos);
            out.writeByte(kind);
            out.writeInt(a);
            out.writeInt(b);
            out.writeInt(c);
            out.writeInt(d);
            out.writeInt(e);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @Override
    public void clientClickAction(long nanos, int actionNumber) {
        try {
            head(TraceFormat.CLIENT_CLICK_ACTION, nanos);
            out.writeShort(actionNumber);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientClickedItem(long nanos, int itemId) {
        try {
            head(TraceFormat.CLIENT_CLICKED_ITEM, nanos);
            out.writeShort(itemId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void statusPing(long nanos, long rttNanos, long ageNanos) {
        try {
            head(TraceFormat.STATUS_PING, nanos);
            out.writeLong(rttNanos);
            out.writeLong(ageNanos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientAbilities(long nanos, int flags) {
        try {
            head(TraceFormat.CLIENT_ABILITIES, nanos);
            out.writeByte(flags);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
        try {
            head(TraceFormat.CLIENT_INTERACT_ENTITY, nanos);
            out.writeInt(entityId);
            out.writeByte(at ? 1 : 0);
            if (at) {
                out.writeFloat(x);
                out.writeFloat(y);
                out.writeFloat(z);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverHealth(long nanos, float health, int food) {
        try {
            head(TraceFormat.SERVER_HEALTH, nanos);
            out.writeFloat(health);
            out.writeByte(Math.max(0, Math.min(255, food)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverGameMode(long nanos, int gameMode) {
        try {
            head(TraceFormat.SERVER_GAME_MODE, nanos);
            out.writeByte(gameMode);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        try {
            head(TraceFormat.SERVER_JOIN_GAME, nanos);
            out.writeInt(selfEntityId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        try {
            head(TraceFormat.SERVER_ATTACH_ENTITY, nanos);
            out.writeInt(entityId);
            out.writeInt(vehicleId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
        try {
            head(TraceFormat.SERVER_CAMERA, nanos);
            out.writeInt(entityId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
        try {
            head(TraceFormat.SERVER_ENTITY_VELOCITY, nanos);
            out.writeInt(entityId);
            out.writeShort(velX);
            out.writeShort(velY);
            out.writeShort(velZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        try {
            head(TraceFormat.TRACE_SELF_STATE, nanos);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeFloat(yaw);
            out.writeFloat(pitch);
            out.writeBoolean(onGround);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
        try {
            head(TraceFormat.SERVER_EXPLOSION, nanos);
            out.writeFloat(motionX);
            out.writeFloat(motionY);
            out.writeFloat(motionZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        try {
            head(TraceFormat.SERVER_ENTITY_EFFECT, nanos);
            out.writeInt(entityId);
            out.writeByte(effectId);
            out.writeByte(amplifier);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        try {
            head(TraceFormat.SERVER_REMOVE_ENTITY_EFFECT, nanos);
            out.writeInt(entityId);
            out.writeByte(effectId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        try {
            head(TraceFormat.CLIENT_HELD_ITEM_CHANGE, nanos);
            out.writeByte(slot);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
        try {
            head(TraceFormat.CLIENT_WINDOW_CLICK, nanos);
            out.writeByte(windowId);
            out.writeShort(slot);
            out.writeByte(button);
            out.writeByte(mode);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        try {
            head(TraceFormat.CLIENT_CLOSE_WINDOW, nanos);
            out.writeByte(windowId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void clientStatus(long nanos, int action) {
        try {
            head(TraceFormat.CLIENT_STATUS, nanos);
            out.writeByte(action);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
        try {
            head(TraceFormat.SERVER_OPEN_WINDOW, nanos);
            out.writeByte(windowId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverCloseWindow(long nanos, int windowId) {
        try {
            head(TraceFormat.SERVER_CLOSE_WINDOW, nanos);
            out.writeByte(windowId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
        try {
            head(TraceFormat.SERVER_HELD_ITEM_CHANGE, nanos);
            out.writeByte(slot);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void traceItemUse(long nanos, int kind) {
        try {
            head(TraceFormat.TRACE_ITEM_USE, nanos);
            out.writeByte(kind);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverSetSlot(long nanos, int windowId, int slot) {
        try {
            head(TraceFormat.SERVER_SET_SLOT, nanos);
            out.writeByte(windowId);
            out.writeShort(slot);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverSlotItem(long nanos, int windowId, int slot, int item) {
        try {
            head(TraceFormat.SERVER_SLOT_ITEM, nanos);
            out.writeByte(windowId);
            out.writeShort(slot);
            out.writeInt(item);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverViaAttackSpeed(long nanos, float speed) {
        try {
            head(TraceFormat.SERVER_VIA_ATTACK_SPEED, nanos);
            out.writeFloat(speed);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverWindowItems(long nanos, int windowId) {
        try {
            head(TraceFormat.SERVER_WINDOW_ITEMS, nanos);
            out.writeByte(windowId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
        try {
            head(TraceFormat.DIG_TARGET, nanos);
            out.writeInt(x);
            out.writeInt(y);
            out.writeInt(z);
            out.writeShort(blockId);
            out.writeShort(itemId);
            out.writeShort(efficiency);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        try {
            head(TraceFormat.PLACE_TARGET, nanos);
            out.writeInt(x);
            out.writeInt(y);
            out.writeInt(z);
            out.writeByte(cursorX);
            out.writeByte(cursorY);
            out.writeByte(cursorZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void traceBlock(long nanos, int x, int y, int z, int state) {
        try {
            head(TraceFormat.TRACE_BLOCK, nanos);
            out.writeInt(x);
            out.writeShort(y);
            out.writeInt(z);
            out.writeShort(state);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
        try {
            head(TraceFormat.TRACE_CHUNK, nanos);
            out.writeByte(kind);
            out.writeInt(chunkX);
            out.writeInt(chunkZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void traceEntityView(long nanos, int entityId, double minX, double minY, double minZ, double maxX,
                                double maxY, double maxZ) {
        try {
            head(TraceFormat.TRACE_ENTITY_VIEW, nanos);
            out.writeInt(entityId);
            out.writeDouble(minX);
            out.writeDouble(minY);
            out.writeDouble(minZ);
            out.writeDouble(maxX);
            out.writeDouble(maxY);
            out.writeDouble(maxZ);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
        try {
            head(TraceFormat.TRACE_SCAN, nanos);
            out.writeBoolean(reset);
            out.writeInt(x0);
            out.writeShort(y0);
            out.writeInt(z0);
            out.writeInt(x1);
            out.writeShort(y1);
            out.writeInt(z1);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
        try {
            head(TraceFormat.SERVER_ABILITIES, nanos);
            out.writeByte(flags);
            out.writeFloat(flySpeed);
            out.writeFloat(walkSpeed);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                    int[] operations) {
        try {
            head(TraceFormat.SERVER_MOVEMENT_SPEED, nanos);
            out.writeDouble(base);
            out.writeShort(amounts.length);
            for (int i = 0; i < amounts.length; i++) {
                out.writeLong(uuidMost[i]);
                out.writeLong(uuidLeast[i]);
                out.writeDouble(amounts[i]);
                out.writeByte(operations[i]);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Longest flag detail written; longer ones are cut (the full text is in {@code violations.log}). */
    public static final int MAX_FLAG_DETAIL = 240;

    @Override
    public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude, int pingMillis,
                          String detail) {
        try {
            head(TraceFormat.TRACE_FLAG, nanos);
            out.writeUTF(check);
            out.writeBoolean(confirmed);
            out.writeInt(count);
            out.writeFloat(magnitude);
            out.writeInt(pingMillis);
            String d = detail == null ? "" : scrub.length == 0 ? detail : scrub(detail, scrub);
            out.writeUTF(d.length() > MAX_FLAG_DETAIL ? d.substring(0, MAX_FLAG_DETAIL) : d);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void flush() throws IOException {
        out.flush();
    }

    @Override
    public void close() throws IOException {
        out.writeByte(TraceFormat.TYPE_END);
        out.close();
    }
}
