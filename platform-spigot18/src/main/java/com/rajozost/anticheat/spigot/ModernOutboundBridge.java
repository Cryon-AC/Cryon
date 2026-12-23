package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.potion.PotionType;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChangeGameState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerExplosion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerInitializeWorldBorder;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenHorseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTickingState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTickingStep;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateHealth;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWorldBorderCenter;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWorldBorderSize;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayWorldBorderLerpSize;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.self.ClientBorder;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * {@link OutboundBridge} of a modern server, its own class for the same reason as {@link ModernInboundBridge}: the
 * 1.8.8 bridge reads several packets straight from their 1.8 bytes. So far our pings, teleports, the server's
 * keep-alives and {@code /tick}, the windows and slots, end crystals, and what decides an attack: other players with
 * their moves, poses and scales, and the client's own reach, scale, pose, vehicle, game mode, abilities and camera. And
 * what moves the client: knockback, effects, attributes, its flags and the world border.
 */
final class ModernOutboundBridge implements PacketListener {

    /** {@code VecDeltaCodec}: a relative move is in 1/4096 blocks. */
    private static final double DELTA_STEPS = 4096.0D;
    /** {@code Entity.DATA_POSE}. */
    private static final int POSE_INDEX = 6;
    /** {@code Entity.DATA_SHARED_FLAGS_ID}. */
    private static final int FLAGS_INDEX = 0;
    /** {@code LivingEntity.DATA_LIVING_ENTITY_FLAGS}. */
    private static final int USE_INDEX = 8;
    /** {@code LivingEntity.DATA_HEALTH_ID}. */
    private static final int HEALTH_INDEX = 9;
    /** The pose ids since 1.17, which {@link ConnectionEvents#serverEntityPose} uses. */
    private static final ClientVersion POSE_IDS = ClientVersion.V_1_20_5;
    /** Effects are numbered from 0 since 1.20.5, one less than {@link ConnectionEvents#serverEntityEffect} counts. */
    private static final ClientVersion EFFECT_IDS = ClientVersion.V_1_20_5;
    private static final int RELATIVE_X = 1;
    private static final int RELATIVE_Y = 2;
    private static final int RELATIVE_Z = 4;

    /** {@code EntityEvent.TALISMAN_ACTIVATE}. */
    private static final int TOTEM_POP = 35;

    private final SessionRegistry sessions;
    private final ModernWindows windows;
    private final int serverProtocol;
    /** False on 26.3+, whose moves carry steps of their own ({@code tracking/StepRows}): not read yet. */
    private final boolean entities;
    private final boolean blocks;

    ModernOutboundBridge(SessionRegistry sessions, int serverProtocol) {
        this.sessions = sessions;
        this.serverProtocol = serverProtocol;
        this.windows = new ModernWindows(serverProtocol);
        this.entities = tracksEntities(serverProtocol);
        this.blocks = sessions.engine().blocks() != null;
    }

    /** Whether the bridge follows other players on such a server, so that attacks can be judged. */
    static boolean tracksEntities(int serverProtocol) {
        return serverProtocol < Protocols.V26_3;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        long t0 = System.nanoTime();
        try {
            handleSend(event, t0);
        } finally {
            Perf.record(Perf.Section.OUTBOUND, System.nanoTime() - t0);
        }
    }

    private void handleSend(PacketSendEvent event, long now) {
        PacketTypeCommon common = event.getPacketType();
        if (!(common instanceof PacketType.Play.Server) || event.isCancelled()) {
            return;
        }
        PacketType.Play.Server type = (PacketType.Play.Server) common;
        if (!reads(type)) {
            return;
        }
        Session session = sessions.get(event.getUser());
        if (session == null) {
            return;
        }
        ConnectionEvents sink = session.sink();
        switch (type) {
            case PING: {
                int id = new WrapperPlayServerPing(event).getId();
                if (ModernInboundBridge.ownPing(id)) {
                    sink.serverTransaction(now, 0, (short) id, false);
                }
                break;
            }
            case KEEP_ALIVE:
                sink.serverKeepAlive(now, new WrapperPlayServerKeepAlive(event).getId());
                break;
            case PLAYER_POSITION_AND_LOOK: {
                WrapperPlayServerPlayerPositionAndLook to = new WrapperPlayServerPlayerPositionAndLook(event);
                Vector3d motion = to.getDeltaMovement();
                sink.serverTeleport(now, to.getTeleportId(), to.getX(), to.getY(), to.getZ(), motion.getX(),
                        motion.getY(), motion.getZ(), to.getYaw(), to.getPitch(), to.getRelativeFlags().getFullMask());
                break;
            }
            case PLAYER_ROTATION: {
                WrapperPlayServerPlayerRotation to = new WrapperPlayServerPlayerRotation(event);
                sink.serverRotation(now, to.getYaw(), to.getPitch(), (to.isRelativeYaw() ? PlayerContext.RELATIVE_YAW : 0)
                        | (to.isRelativePitch() ? PlayerContext.RELATIVE_PITCH : 0));
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            }
            case FACE_PLAYER:
                sink.serverRotation(now, 0F, 0F, ConnectionEvents.ROTATION_LOOK_AT);
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            case TICKING_STATE: {
                WrapperPlayServerTickingState state = new WrapperPlayServerTickingState(event);
                sink.serverTickRate(now, state.getTickRate(), state.isFrozen());
                break;
            }
            case TICKING_STEP:
                sink.serverTickSteps(now, new WrapperPlayServerTickingStep(event).getTickSteps());
                break;
            case RESPAWN:
                session.riders().clear();
                session.bodySizes.clear();
                if (session.blocks() != null) {
                    session.blocks().newWorld();
                }
                WrapperPlayServerRespawn respawn = new WrapperPlayServerRespawn(event);
                sink.serverRespawnKeeps(now, respawn.getKeptData());
                sink.serverRespawn(now);
                sink.serverGameMode(now, respawn.getGameMode().getId());
                if (session.ownAttributes.respawn(sink, now, session.context().selfEntityId(), session.protocol(),
                        (respawn.getKeptData() & ConnectionEvents.RESPAWN_KEEPS_ATTRIBUTES) != 0)) {
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            case ENTITY_VELOCITY:
                if (own(event, session)) {
                    WrapperPlayServerEntityVelocity velocity = new WrapperPlayServerEntityVelocity(event);
                    if (velocity.getEntityId() == session.context().selfEntityId()) {
                        // Between two pings, as in OutboundBridge: which tick takes it is known best then.
                        session.writeTransactionBeforeSend();
                        Vector3d v = velocity.getVelocity();
                        sink.serverOwnMotion(now, false, v.getX(), v.getY(), v.getZ());
                        OutboundBridge.schedulePostTransaction(event, session);
                    }
                }
                break;
            case EXPLOSION: {
                Vector3d push = new WrapperPlayServerExplosion(event).getKnockback();
                if (push != null && (push.getX() != 0.0D || push.getY() != 0.0D || push.getZ() != 0.0D)) {
                    session.writeTransactionBeforeSend();
                    sink.serverOwnMotion(now, true, push.getX(), push.getY(), push.getZ());
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            }
            case ENTITY_EFFECT:
                if (own(event, session)) {
                    WrapperPlayServerEntityEffect effect = new WrapperPlayServerEntityEffect(event);
                    int id = effect(effect.getPotionType());
                    if (id > 0) {
                        sink.serverEntityEffect(now, effect.getEntityId(), id, effect.getEffectAmplifier());
                        OutboundBridge.schedulePostTransaction(event, session);
                    }
                }
                break;
            case REMOVE_ENTITY_EFFECT:
                if (own(event, session)) {
                    WrapperPlayServerRemoveEntityEffect effect = new WrapperPlayServerRemoveEntityEffect(event);
                    int id = effect(effect.getPotionType());
                    if (id > 0) {
                        sink.serverRemoveEntityEffect(now, effect.getEntityId(), id);
                        OutboundBridge.schedulePostTransaction(event, session);
                    }
                }
                break;
            case INITIALIZE_WORLD_BORDER: {
                WrapperPlayServerInitializeWorldBorder border = new WrapperPlayServerInitializeWorldBorder(event);
                sink.serverWorldBorder(now, ClientBorder.INITIALIZE, border.getX(), border.getZ(),
                        border.getOldDiameter(), border.getNewDiameter(), borderMillis(border.getSpeed()),
                        border.getPortalTeleportBoundary());
                break;
            }
            case WORLD_BORDER_CENTER: {
                WrapperPlayServerWorldBorderCenter border = new WrapperPlayServerWorldBorderCenter(event);
                sink.serverWorldBorder(now, ClientBorder.SET_CENTER, border.getX(), border.getZ(), 0.0D, 0.0D, 0L, 0);
                break;
            }
            case WORLD_BORDER_SIZE:
                sink.serverWorldBorder(now, ClientBorder.SET_SIZE, 0.0D, 0.0D, 0.0D,
                        new WrapperPlayServerWorldBorderSize(event).getDiameter(), 0L, 0);
                break;
            case WORLD_BORDER_LERP_SIZE: {
                WrapperPlayWorldBorderLerpSize border = new WrapperPlayWorldBorderLerpSize(event);
                sink.serverWorldBorder(now, ClientBorder.LERP_SIZE, 0.0D, 0.0D, border.getOldDiameter(),
                        border.getNewDiameter(), borderMillis(border.getSpeed()), 0);
                break;
            }
            case UPDATE_HEALTH: {
                WrapperPlayServerUpdateHealth health = new WrapperPlayServerUpdateHealth(event);
                sink.serverHealth(now, health.getHealth(), health.getFood());
                if (health.getHealth() <= 0.0F) {
                    died(event, session, now);
                }
                break;
            }
            case CHANGE_GAME_STATE: {
                WrapperPlayServerChangeGameState state = new WrapperPlayServerChangeGameState(event);
                if (state.getReason() == WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE) {
                    sink.serverGameMode(now, (int) state.getValue());
                }
                break;
            }
            case PLAYER_ABILITIES: {
                WrapperPlayServerPlayerAbilities abilities = new WrapperPlayServerPlayerAbilities(event);
                int flags = (abilities.isInGodMode() ? 1 : 0) | (abilities.isFlying() ? 2 : 0)
                        | (abilities.isFlightAllowed() ? 4 : 0) | (abilities.isInCreativeMode() ? 8 : 0);
                sink.serverAbilities(now, flags, abilities.getFlySpeed(), abilities.getFOVModifier());
                break;
            }
            case CAMERA: {
                int camera = new WrapperPlayServerCamera(event).getCameraId();
                sink.serverCamera(now, camera);
                int self = session.context().selfEntityId();
                if (self == -1 || camera != self) {
                    session.camera().cameraAway(session.context().latency().sentSequence());
                }
                break;
            }
            case OPEN_WINDOW:
                sink.serverOpenWindow(now, new WrapperPlayServerOpenWindow(event).getContainerId());
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            case OPEN_HORSE_WINDOW:
                sink.serverOpenWindow(now, new WrapperPlayServerOpenHorseWindow(event).getWindowId());
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            case CLOSE_WINDOW:
                sink.serverCloseWindow(now, new WrapperPlayServerCloseWindow(event).getWindowId());
                break;
            case HELD_ITEM_CHANGE: {
                int slot = new WrapperPlayServerHeldItemChange(event).getSlot();
                session.setHeldSlot(slot);
                sink.serverHeldItemChange(now, slot);
                break;
            }
            case SET_SLOT:
                windows.setSlot(event.getByteBuf(), sink, now);
                break;
            case SET_PLAYER_INVENTORY:
                windows.setPlayerInventory(event.getByteBuf(), sink, now);
                break;
            case WINDOW_ITEMS:
                windows.windowItems(event.getByteBuf(), sink, now);
                break;
            case SPAWN_ENTITY: {
                WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(event);
                Vector3d at = spawn.getPosition();
                int kind = spawn.getEntityType() == EntityTypes.PLAYER ? -1
                        : spawn.getEntityType() == EntityTypes.END_CRYSTAL ? ConnectionEvents.SPAWN_END_CRYSTAL : 0;
                if (kind != 0) {
                    sink.serverEntitySpawn(now, spawn.getEntityId(), kind, at.getX(), at.getY(), at.getZ());
                    OutboundBridge.schedulePostTransaction(event, session);
                } else {
                    // Pushes and boats move the client about where they are: no answer needs to tell the tick.
                    session.bodySizes.spawned(sink, now, spawn.getEntityId(), spawn.getEntityType(), at.getX(), at.getY(),
                            at.getZ());
                }
                break;
            }
            case ENTITY_RELATIVE_MOVE:
                move(event, session, now, false);
                break;
            case ENTITY_RELATIVE_MOVE_AND_ROTATION:
                move(event, session, now, true);
                break;
            case ENTITY_ROTATION:
                if (follows(event, session)) {
                    WrapperPlayServerEntityRotation rotation = new WrapperPlayServerEntityRotation(event);
                    sink.serverEntityRotation(now, rotation.getEntityId(), rotation.isOnGround());
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            case ENTITY_POSITION_SYNC:
                if (moves(event, session)) {
                    WrapperPlayServerEntityPositionSync sync = new WrapperPlayServerEntityPositionSync(event);
                    Vector3d to = sync.getValues().getPosition();
                    sink.serverEntityPosition(now, sync.getId(), to.getX(), to.getY(), to.getZ(), true, sync.isOnGround());
                    moved(event, session, sync.getId());
                }
                break;
            case ENTITY_TELEPORT:
                if (moves(event, session)) {
                    teleport(event, session, now);
                }
                break;
            case ENTITY_STATUS: {
                WrapperPlayServerEntityStatus status = new WrapperPlayServerEntityStatus(event);
                if (status.getStatus() == TOTEM_POP && status.getEntityId() == session.context().selfEntityId()) {
                    sink.serverTotemPop(now);
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                if (entities) {
                    session.bodySizes.status(session.context(), sink, now, status.getEntityId(), status.getStatus());
                }
                break;
            }
            case DESTROY_ENTITIES: {
                int[] ids = new WrapperPlayServerDestroyEntities(event).getEntityIds();
                session.riders().removed(sink, now, ids);
                session.bodySizes.removed(ids);
                sink.serverDestroyEntities(now, ids);
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            }
            case SET_PASSENGERS: {
                WrapperPlayServerSetPassengers riders = new WrapperPlayServerSetPassengers(event);
                if (session.riders().set(session.context(), sink, now, riders.getEntityId(), riders.getPassengers())) {
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            }
            case ENTITY_METADATA:
                if (follows(event, session)) {
                    metadata(event, session, now);
                } else if (session.bodySizes.changes(EspShield.peekEntityId(event))) {
                    size(event, session, now);
                }
                break;
            case UPDATE_ATTRIBUTES:
                if (moves(event, session)) {
                    attributes(event, session, now);
                }
                break;
            default:
                if (session.blocks() != null) {
                    session.blocks().sent(event, type, now);
                }
                break;
        }
    }

    /** The packets {@link #handleSend} reads: most of a server's others need no session. */
    private boolean reads(PacketType.Play.Server type) {
        switch (type) {
            case PING:
            case KEEP_ALIVE:
            case PLAYER_POSITION_AND_LOOK:
            case PLAYER_ROTATION:
            case FACE_PLAYER:
            case TICKING_STATE:
            case TICKING_STEP:
            case RESPAWN:
            case UPDATE_HEALTH:
            case CHANGE_GAME_STATE:
            case PLAYER_ABILITIES:
            case CAMERA:
            case OPEN_WINDOW:
            case OPEN_HORSE_WINDOW:
            case CLOSE_WINDOW:
            case HELD_ITEM_CHANGE:
            case SET_SLOT:
            case SET_PLAYER_INVENTORY:
            case WINDOW_ITEMS:
            case ENTITY_STATUS:
            case ENTITY_VELOCITY:
            case EXPLOSION:
            case ENTITY_EFFECT:
            case REMOVE_ENTITY_EFFECT:
            case INITIALIZE_WORLD_BORDER:
            case WORLD_BORDER_CENTER:
            case WORLD_BORDER_SIZE:
            case WORLD_BORDER_LERP_SIZE:
                return true;
            case SPAWN_ENTITY:
            case ENTITY_RELATIVE_MOVE:
            case ENTITY_RELATIVE_MOVE_AND_ROTATION:
            case ENTITY_ROTATION:
            case ENTITY_POSITION_SYNC:
            case ENTITY_TELEPORT:
            case DESTROY_ENTITIES:
            case SET_PASSENGERS:
            case ENTITY_METADATA:
            case UPDATE_ATTRIBUTES:
                return entities;
            default:
                return blocks && BlockFeed.reads(type);
        }
    }

    /** Whether the packet, which starts with an entity id, is about a player the client shows or about itself. */
    private static boolean follows(PacketSendEvent event, Session session) {
        // -1 once another listener has read the packet: then its wrapper decodes for free.
        int id = EspShield.peekEntityId(event);
        return id == -1 || id == session.context().selfEntityId() || session.context().entities().get(id) != null;
    }

    /** Whether the packet, which starts with an entity id, is about one of those or an entity that may push the client. */
    private static boolean moves(PacketSendEvent event, Session session) {
        return follows(event, session) || session.context().bodies().has(EspShield.peekEntityId(event));
    }

    /** A player's move is dated by the client's answer; the others' places only need to be roughly known. */
    private static void moved(PacketSendEvent event, Session session, int id) {
        if (session.context().entities().get(id) != null) {
            OutboundBridge.schedulePostTransaction(event, session);
        }
    }

    /** Whether the packet, which starts with an entity id, may be about the client itself. */
    private static boolean own(PacketSendEvent event, Session session) {
        int id = EspShield.peekEntityId(event);
        return id == -1 || id == session.context().selfEntityId();
    }

    /** 0 for an effect that is newer than 1.20.5 and moves nobody. */
    private static int effect(PotionType type) {
        return type == null ? 0 : type.getId(EFFECT_IDS) + 1;
    }

    /** 1.21.11+ write the time of a moving border in ticks ({@code WorldBorder.MovingBorderExtent}). */
    private long borderMillis(long time) {
        return serverProtocol >= Protocols.V1_21_11 ? time * 50L : time;
    }

    /** {@code ClientboundMoveEntityPacket.Pos} and {@code .PosRot}: one for every moving entity in sight, read raw. */
    private static void move(PacketSendEvent event, Session session, long now, boolean rotates) {
        int id;
        int dx;
        int dy;
        int dz;
        boolean onGround;
        if (event.getLastUsedWrapper() == null) {
            Object buf = event.getByteBuf();
            int start = ByteBufHelper.readerIndex(buf);
            try {
                id = ByteBufHelper.readVarInt(buf);
                if (!session.context().bodies().has(id)) {
                    return;
                }
                dx = ByteBufHelper.readShort(buf);
                dy = ByteBufHelper.readShort(buf);
                dz = ByteBufHelper.readShort(buf);
                if (rotates) {
                    ByteBufHelper.readShort(buf);
                }
                onGround = ByteBufHelper.readBoolean(buf);
            } finally {
                ByteBufHelper.readerIndex(buf, start);
            }
        } else if (rotates) {
            WrapperPlayServerEntityRelativeMoveAndRotation move = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            id = move.getEntityId();
            dx = steps(move.getDeltaX());
            dy = steps(move.getDeltaY());
            dz = steps(move.getDeltaZ());
            onGround = move.isOnGround();
        } else {
            WrapperPlayServerEntityRelativeMove move = new WrapperPlayServerEntityRelativeMove(event);
            id = move.getEntityId();
            dx = steps(move.getDeltaX());
            dy = steps(move.getDeltaY());
            dz = steps(move.getDeltaZ());
            onGround = move.isOnGround();
        }
        if (!session.context().bodies().has(id)) {
            return;
        }
        session.sink().serverEntityDelta(now, id, dx, dy, dz, onGround);
        moved(event, session, id);
    }

    private static int steps(double blocks) {
        return (int) Math.round(blocks * DELTA_STEPS);
    }

    /**
     * Up to 1.21.1 how the server states a position. From 1.21.2 on only what a vehicle's riders and plugins get: axes
     * may be relative (to the target of the running interpolation, which is the last position sent).
     */
    private void teleport(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerEntityTeleport teleport = new WrapperPlayServerEntityTeleport(event);
        Vector3d to = teleport.getPosition();
        double x = to.getX();
        double y = to.getY();
        double z = to.getZ();
        boolean base = serverProtocol < Protocols.V1_21_2;
        int id = teleport.getEntityId();
        TrackedPlayer entity = session.context().entities().get(id);
        double[] from = session.bodySizes.at;
        if (entity != null) {
            from[0] = entity.serverX();
            from[1] = entity.serverY();
            from[2] = entity.serverZ();
        } else if (!session.context().bodies().place(id, from)) {
            return;
        }
        if (!base) {
            int relative = teleport.getRelativeFlags().getFullMask();
            x += (relative & RELATIVE_X) != 0 ? from[0] : 0.0D;
            y += (relative & RELATIVE_Y) != 0 ? from[1] : 0.0D;
            z += (relative & RELATIVE_Z) != 0 ? from[2] : 0.0D;
        }
        session.sink().serverEntityPosition(now, id, x, y, z, base, teleport.isOnGround());
        moved(event, session, id);
    }

    private static void metadata(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(event);
        boolean self = metadata.getEntityId() == session.context().selfEntityId();
        for (EntityData<?> data : metadata.getEntityMetadata()) {
            if (self && data.getIndex() == FLAGS_INDEX && data.getValue() instanceof Byte) {
                session.sink().serverSelfFlags(now, (Byte) data.getValue() & 0xFF);
                OutboundBridge.schedulePostTransaction(event, session);
            } else if (self && data.getIndex() == USE_INDEX && data.getValue() instanceof Byte) {
                session.sink().serverSelfUse(now, (Byte) data.getValue() & 0xFF);
                OutboundBridge.schedulePostTransaction(event, session);
            } else if (data.getIndex() == POSE_INDEX && data.getValue() instanceof EntityPose) {
                session.sink().serverEntityPose(now, metadata.getEntityId(), ((EntityPose) data.getValue()).getId(POSE_IDS));
                OutboundBridge.schedulePostTransaction(event, session);
            } else if (data.getIndex() == HEALTH_INDEX && data.getValue() instanceof Float
                    && (Float) data.getValue() <= 0.0F && self) {
                died(event, session, now);
            }
        }
    }

    /** A slime's, or a phantom's. */
    private static void size(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(event);
        for (EntityData<?> data : metadata.getEntityMetadata()) {
            if (data.getIndex() == BodySizes.SIZE_INDEX && data.getValue() instanceof Integer) {
                session.bodySizes.resized(session.context(), session.sink(), now, metadata.getEntityId(),
                        (Integer) data.getValue());
            }
        }
    }

    /** The client's own health is 0: it is dead from there on ({@code LivingEntity.isDeadOrDying}). */
    private static void died(PacketSendEvent event, Session session, long now) {
        session.sink().serverSelfDeath(now);
        OutboundBridge.schedulePostTransaction(event, session);
    }

    private static void attributes(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerUpdateAttributes attributes = new WrapperPlayServerUpdateAttributes(event);
        boolean self = attributes.getEntityId() == session.context().selfEntityId();
        for (WrapperPlayServerUpdateAttributes.Property p : attributes.getProperties()) {
            Attribute a = p.getAttribute();
            if (self && a == Attributes.MOVEMENT_SPEED) {
                session.ownAttributes.speed(session.sink(), now, p);
                OutboundBridge.schedulePostTransaction(event, session);
                continue;
            }
            int attribute = a == Attributes.SCALE ? ConnectionEvents.ATTRIBUTE_SCALE : self ? OwnAttributes.of(a) : -1;
            if (attribute != -1) {
                if (self) {
                    session.ownAttributes.set(attribute, p.calcValue(), p.getValue());
                }
                session.sink().serverEntityAttribute(now, attributes.getEntityId(), attribute, p.calcValue());
                if (self) {
                    OutboundBridge.schedulePostTransaction(event, session);
                } else {
                    moved(event, session, attributes.getEntityId());
                }
            }
        }
    }
}
