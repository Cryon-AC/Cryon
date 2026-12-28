package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.vector.positionpath.SteppedPositionPath;
import com.github.retrooper.packetevents.protocol.vector.vecdelta.LinearVecDelta;
import com.github.retrooper.packetevents.protocol.vector.vecdelta.SteppedVecDelta;
import com.github.retrooper.packetevents.protocol.vector.vecdelta.VecDelta;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChangeGameState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenHorseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTickingState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTickingStep;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateHealth;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.List;

/**
 * {@link OutboundBridge} of a modern server, its own class for the same reason as {@link ModernInboundBridge}: the
 * 1.8.8 bridge reads several packets straight from their 1.8 bytes. So far our pings, teleports, the server's
 * keep-alives and {@code /tick}, the windows and slots, end crystals, and what decides an attack: other players with
 * their moves, poses and scales, and the client's own reach, scale, pose, vehicle, game mode, abilities and camera.
 */
final class ModernOutboundBridge implements PacketListener {

    /** {@code VecDeltaCodec}: a relative move is in 1/4096 blocks. */
    private static final double DELTA_STEPS = 4096.0D;
    /** {@code Entity.DATA_POSE}. */
    private static final int POSE_INDEX = 6;
    /** {@code LivingEntity.DATA_HEALTH_ID}. */
    private static final int HEALTH_INDEX = 9;
    /** The pose ids since 1.17, which {@link ConnectionEvents#serverEntityPose} uses. */
    private static final ClientVersion POSE_IDS = ClientVersion.V_1_20_5;
    private static final int RELATIVE_X = 1;
    private static final int RELATIVE_Y = 2;
    private static final int RELATIVE_Z = 4;

    /** {@code EntityEvent.TALISMAN_ACTIVATE}. */
    private static final int TOTEM_POP = 35;

    private final SessionRegistry sessions;
    private final FailureLog failures;
    private final ModernWindows windows;
    private final int serverProtocol;
    /** 26.3+: an entity's moves and position syncs are paths of steps with their ticks. */
    private final boolean steps;
    private final boolean entities;
    private final boolean blocks;

    ModernOutboundBridge(SessionRegistry sessions, int serverProtocol, FailureLog failures) {
        this.sessions = sessions;
        this.failures = failures;
        this.serverProtocol = serverProtocol;
        this.windows = new ModernWindows(serverProtocol);
        this.steps = Protocols.statesSteps(serverProtocol);
        this.entities = tracksEntities(serverProtocol);
        this.blocks = sessions.engine().blocks() != null;
    }

    /** Whether the bridge follows other players on such a server, so that attacks can be judged. */
    static boolean tracksEntities(int serverProtocol) {
        return serverProtocol < Protocols.V26_4; // PacketEvents 2.14.0 reads servers up to 26.3
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        long t0 = System.nanoTime();
        try {
            handleSend(event, t0);
        } catch (RuntimeException e) {
            // The packet goes on to the client all the same, as in OutboundBridge.
            failures.failed("Reading the server's " + event.getPacketType().getName(), e);
            Session session = sessions.get(event.getUser());
            if (session != null) {
                session.missed.missed(t0);
            }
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
                if (session.blocks() != null) {
                    session.blocks().newWorld();
                }
                WrapperPlayServerRespawn respawn = new WrapperPlayServerRespawn(event);
                sink.serverRespawnKeeps(now, respawn.getKeptData());
                sink.serverRespawn(now);
                sink.serverGameMode(now, respawn.getGameMode().getId());
                if ((respawn.getKeptData() & ConnectionEvents.RESPAWN_KEEPS_ATTRIBUTES) == 0
                        && session.ownAttributes.newPlayer(sink, now, session.context().selfEntityId(), session.protocol())) {
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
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
            case OPEN_SIGN_EDITOR:
            case OPEN_BOOK:
                // The client puts it in the place of the open window without closing that one.
                sink.serverCloseWindow(now, 0);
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
                int kind = kind(spawn.getEntityType());
                if (kind != 0) {
                    Vector3d at = spawn.getPosition();
                    sink.serverEntitySpawn(now, spawn.getEntityId(), kind, at.getX(), at.getY(), at.getZ());
                    if (kind < ConnectionEvents.SPAWN_OTHER) {
                        OutboundBridge.schedulePostTransaction(event, session);
                    }
                }
                break;
            }
            case ENTITY_RELATIVE_MOVE:
                if (steps) {
                    steppedMove(event, session, now, false);
                } else {
                    move(event, session, now, false);
                }
                break;
            case ENTITY_RELATIVE_MOVE_AND_ROTATION:
                if (steps) {
                    steppedMove(event, session, now, true);
                } else {
                    move(event, session, now, true);
                }
                break;
            case ENTITY_ROTATION:
                if (follows(event, session)) {
                    WrapperPlayServerEntityRotation rotation = new WrapperPlayServerEntityRotation(event);
                    sink.serverEntityRotation(now, rotation.getEntityId(), rotation.isOnGround());
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            case ENTITY_POSITION_SYNC:
                if (follows(event, session)) {
                    WrapperPlayServerEntityPositionSync sync = new WrapperPlayServerEntityPositionSync(event);
                    if (steps && sync.getPosition() instanceof SteppedPositionPath) {
                        path(sink, now, sync, ((SteppedPositionPath) sync.getPosition()).getSteps());
                    } else {
                        Vector3d to = sync.getValues().getPosition();
                        sink.serverEntityPosition(now, sync.getId(), to.getX(), to.getY(), to.getZ(), true,
                                sync.isOnGround());
                    }
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            case ENTITY_TELEPORT:
                if (follows(event, session)) {
                    teleport(event, session, now);
                }
                break;
            case ENTITY_STATUS: {
                WrapperPlayServerEntityStatus status = new WrapperPlayServerEntityStatus(event);
                if (status.getStatus() == TOTEM_POP && status.getEntityId() == session.context().selfEntityId()) {
                    sink.serverTotemPop(now);
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            }
            case DESTROY_ENTITIES: {
                int[] ids = new WrapperPlayServerDestroyEntities(event).getEntityIds();
                session.riders().removed(sink, now, ids);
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
                }
                break;
            case UPDATE_ATTRIBUTES:
                if (follows(event, session)) {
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
            case OPEN_SIGN_EDITOR:
            case OPEN_BOOK:
            case HELD_ITEM_CHANGE:
            case SET_SLOT:
            case SET_PLAYER_INVENTORY:
            case WINDOW_ITEMS:
            case ENTITY_STATUS:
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

    /** The type {@link ConnectionEvents#serverEntitySpawn} gets, or 0 for what no player can hit (items, arrows). */
    static int kind(EntityType type) {
        if (type == EntityTypes.PLAYER) {
            return -1;
        }
        if (type == EntityTypes.END_CRYSTAL) {
            return ConnectionEvents.SPAWN_END_CRYSTAL;
        }
        if (type == EntityTypes.ENDER_DRAGON) {
            return ConnectionEvents.SPAWN_DRAGON;
        }
        return type.isInstanceOf(EntityTypes.LIVINGENTITY) || type.isInstanceOf(EntityTypes.BOAT)
                || type.isInstanceOf(EntityTypes.MINECART_ABSTRACT) || type.isInstanceOf(EntityTypes.ITEM_FRAME)
                || type == EntityTypes.PAINTING || type == EntityTypes.INTERACTION || type == EntityTypes.FIREBALL
                ? ConnectionEvents.SPAWN_OTHER : 0;
    }

    /** Whether the packet, which starts with an entity id, is about a player the client shows or about itself. */
    private static boolean follows(PacketSendEvent event, Session session) {
        // -1 once another listener has read the packet: then its wrapper decodes for free.
        int id = EspShield.peekEntityId(event);
        return id == -1 || id == session.context().selfEntityId() || session.context().entities().get(id) != null;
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
                if (session.context().entities().get(id) == null) {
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
        if (session.context().entities().get(id) == null) {
            return;
        }
        session.sink().serverEntityDelta(now, id, dx, dy, dz, onGround);
        OutboundBridge.schedulePostTransaction(event, session);
    }

    /**
     * 26.3+: as {@link #move}, with the on-ground in the first bit of a VarInt that also counts the steps: each its ticks
     * and its move from the one before, or none and one move for the type's update interval.
     */
    private static void steppedMove(PacketSendEvent event, Session session, long now, boolean rotates) {
        if (event.getLastUsedWrapper() != null) {
            unwrap(event, session, now, rotates);
            return;
        }
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int id = ByteBufHelper.readVarInt(buf);
            if (session.context().entities().get(id) == null) {
                return;
            }
            int properties = ByteBufHelper.readVarInt(buf);
            boolean onGround = (properties & 1) != 0;
            int count = properties >>> 1;
            for (int left = Math.max(1, count); left > 0; left--) {
                if (count > 0) {
                    session.sink().serverEntityStep(now, id, ByteBufHelper.readVarInt(buf), left > 1);
                }
                int dx = ByteBufHelper.readShort(buf);
                int dy = ByteBufHelper.readShort(buf);
                int dz = ByteBufHelper.readShort(buf);
                session.sink().serverEntityDelta(now, id, dx, dy, dz, onGround);
            }
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
        OutboundBridge.schedulePostTransaction(event, session);
    }

    /** {@link #steppedMove} once another listener has read the packet. */
    private static void unwrap(PacketSendEvent event, Session session, long now, boolean rotates) {
        VecDelta delta;
        int id;
        boolean onGround;
        if (rotates) {
            WrapperPlayServerEntityRelativeMoveAndRotation move = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            delta = move.getDelta();
            id = move.getEntityId();
            onGround = move.isOnGround();
        } else {
            WrapperPlayServerEntityRelativeMove move = new WrapperPlayServerEntityRelativeMove(event);
            delta = move.getDelta();
            id = move.getEntityId();
            onGround = move.isOnGround();
        }
        if (session.context().entities().get(id) == null) {
            return;
        }
        if (delta instanceof SteppedVecDelta) {
            List<SteppedVecDelta.DeltaStep> path = ((SteppedVecDelta) delta).steps();
            for (int i = 0; i < path.size(); i++) {
                SteppedVecDelta.DeltaStep step = path.get(i);
                session.sink().serverEntityStep(now, id, step.ticks(), i < path.size() - 1);
                session.sink().serverEntityDelta(now, id, step.dxRaw(), step.dyRaw(), step.dzRaw(), onGround);
            }
        } else if (delta instanceof LinearVecDelta) {
            LinearVecDelta line = (LinearVecDelta) delta;
            session.sink().serverEntityDelta(now, id, line.dxRaw(), line.dyRaw(), line.dzRaw(), onGround);
        }
        OutboundBridge.schedulePostTransaction(event, session);
    }

    /** A position sync of a 26.3+ server that gives the way there: each step's place and its ticks. */
    private static void path(ConnectionEvents sink, long now, WrapperPlayServerEntityPositionSync sync,
                             List<SteppedPositionPath.Step> path) {
        for (int i = 0; i < path.size(); i++) {
            SteppedPositionPath.Step step = path.get(i);
            sink.serverEntityStep(now, sync.getId(), step.tickOffset(), i < path.size() - 1);
            sink.serverEntityPosition(now, sync.getId(), step.x(), step.y(), step.z(), true, sync.isOnGround());
        }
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
        TrackedPlayer entity = session.context().entities().get(teleport.getEntityId());
        if (entity == null) {
            return;
        }
        if (!base) {
            int relative = teleport.getRelativeFlags().getFullMask();
            x += (relative & RELATIVE_X) != 0 ? entity.serverX() : 0.0D;
            y += (relative & RELATIVE_Y) != 0 ? entity.serverY() : 0.0D;
            z += (relative & RELATIVE_Z) != 0 ? entity.serverZ() : 0.0D;
        }
        session.sink().serverEntityPosition(now, teleport.getEntityId(), x, y, z, base, teleport.isOnGround());
        OutboundBridge.schedulePostTransaction(event, session);
    }

    private static void metadata(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(event);
        for (EntityData<?> data : metadata.getEntityMetadata()) {
            if (data.getIndex() == POSE_INDEX && data.getValue() instanceof EntityPose) {
                session.sink().serverEntityPose(now, metadata.getEntityId(), ((EntityPose) data.getValue()).getId(POSE_IDS));
                OutboundBridge.schedulePostTransaction(event, session);
            } else if (data.getIndex() == HEALTH_INDEX && data.getValue() instanceof Float
                    && (Float) data.getValue() <= 0.0F && metadata.getEntityId() == session.context().selfEntityId()) {
                died(event, session, now);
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
            int attribute = a == Attributes.SCALE ? ConnectionEvents.ATTRIBUTE_SCALE
                    : self && a == Attributes.ENTITY_INTERACTION_RANGE ? ConnectionEvents.ATTRIBUTE_ENTITY_RANGE
                    : self && a == Attributes.BLOCK_INTERACTION_RANGE ? ConnectionEvents.ATTRIBUTE_BLOCK_RANGE
                    : self && a == Attributes.STEP_HEIGHT ? ConnectionEvents.ATTRIBUTE_STEP_HEIGHT : -1;
            if (attribute != -1) {
                if (self) {
                    session.ownAttributes.set(attribute, p.calcValue(), p.getValue());
                }
                session.sink().serverEntityAttribute(now, attributes.getEntityId(), attribute, p.calcValue());
                OutboundBridge.schedulePostTransaction(event, session);
            }
        }
    }
}
