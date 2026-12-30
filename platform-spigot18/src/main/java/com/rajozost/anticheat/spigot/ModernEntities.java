package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.vector.positionpath.SteppedPositionPath;
import com.github.retrooper.packetevents.protocol.vector.vecdelta.LinearVecDelta;
import com.github.retrooper.packetevents.protocol.vector.vecdelta.SteppedVecDelta;
import com.github.retrooper.packetevents.protocol.vector.vecdelta.VecDelta;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerProjectilePower;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What a modern server tells the client of entities: the players it can hit with their moves, poses and scales, end
 * crystals, and everyone who may push the client's own player or stand in its way ({@link BodySizes}). Gets what
 * {@link ModernOutboundBridge} does not read itself. Network thread.
 */
final class ModernEntities {

    /** {@code VecDeltaCodec}: a relative move is in 1/4096 blocks. */
    private static final double DELTA_STEPS = 4096.0D;
    /** {@code Entity.DATA_POSE}. */
    private static final int POSE_INDEX = 6;
    /** {@code FireworkRocketEntity.DATA_ATTACHED_TO_TARGET}. */
    private static final int ROCKET_TARGET_INDEX = 9;
    /** The pose ids since 1.17, which {@link ConnectionEvents#serverEntityPose} uses. */
    private static final ClientVersion POSE_IDS = ClientVersion.V_1_20_5;
    private static final int RELATIVE_X = 1;
    private static final int RELATIVE_Y = 2;
    private static final int RELATIVE_Z = 4;

    private final int serverProtocol;
    /** 26.3+: an entity's moves and position syncs are paths of steps with their ticks. */
    private final boolean steps;
    private final EntityBoxes boxes;
    /** What {@link ConnectionEvents#serverSpawnFireball} calls the fireballs that can be picked, or not, as on 1.8. */
    private final Map<EntityType, Integer> fireballs = new HashMap<>();

    ModernEntities(int serverProtocol, ServerEngine engine) {
        this.serverProtocol = serverProtocol;
        this.steps = Protocols.statesSteps(serverProtocol);
        this.boxes = new EntityBoxes(serverProtocol, engine.entitySizes());
        fireball(engine, EntityTypes.FIREBALL, Fireballs.LARGE);
        fireball(engine, EntityTypes.SMALL_FIREBALL, Fireballs.SMALL);
        fireball(engine, EntityTypes.WITHER_SKULL, Fireballs.WITHER_SKULL);
    }

    private void fireball(ServerEngine engine, EntityType type, int kind) {
        if (engine.picksProjectile(type.getName().toString()) == (kind == Fireballs.LARGE)) {
            fireballs.put(type, kind);
        }
    }

    static boolean reads(PacketType.Play.Server type) {
        switch (type) {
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
            case PROJECTILE_POWER:
                return true;
            default:
                return false;
        }
    }

    void sent(PacketSendEvent event, PacketType.Play.Server type, Session session, long now) {
        ConnectionEvents sink = session.sink();
        switch (type) {
            case SPAWN_ENTITY:
                spawn(event, session, sink, now);
                break;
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
                } else if (EspShield.peekEntityId(event) == session.lastRocket) {
                    rocket(event, session, now);
                }
                break;
            case UPDATE_ATTRIBUTES:
                if (moves(event, session)) {
                    attributes(event, session, now);
                }
                break;
            case PROJECTILE_POWER:
                if (flies(event, session)) {
                    WrapperPlayServerProjectilePower power = new WrapperPlayServerProjectilePower(event);
                    boolean vector = serverProtocol < Protocols.V1_21; // later one number, PacketEvents' three alike
                    sink.serverFireballMotion(now, power.getEntityId(), true, power.getPowerX(),
                            vector ? power.getPowerY() : 0.0D, vector ? power.getPowerZ() : 0.0D);
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            default:
                moved(event, type, session, sink, now);
                break;
        }
    }

    private void moved(PacketSendEvent event, PacketType.Play.Server type, Session session, ConnectionEvents sink,
                       long now) {
        switch (type) {
            case ENTITY_RELATIVE_MOVE:
            case ENTITY_RELATIVE_MOVE_AND_ROTATION: {
                boolean rotates = type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION;
                if (steps) {
                    steppedMove(event, session, now, rotates);
                } else {
                    move(event, session, now, rotates);
                }
                break;
            }
            case ENTITY_ROTATION:
                if (follows(event, session)) {
                    WrapperPlayServerEntityRotation rotation = new WrapperPlayServerEntityRotation(event);
                    sink.serverEntityRotation(now, rotation.getEntityId(), rotation.isOnGround());
                    OutboundBridge.schedulePostTransaction(event, session);
                }
                break;
            case ENTITY_POSITION_SYNC:
                if (moves(event, session)) {
                    sync(event, session, now);
                }
                break;
            case ENTITY_TELEPORT:
                if (moves(event, session)) {
                    teleport(event, session, now);
                }
                break;
            default:
                break;
        }
    }

    private void spawn(PacketSendEvent event, Session session, ConnectionEvents sink, long now) {
        WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(event);
        Integer fireball = fireballs.get(spawn.getEntityType());
        if (fireball != null) {
            Vector3d at = spawn.getPosition();
            Vector3d speed = spawn.getVelocity().orElse(Vector3d.zero());
            sink.serverSpawnFireball(now, spawn.getEntityId(), fireball, at.getX(), at.getY(), at.getZ(), speed.getX(),
                    speed.getY(), speed.getZ());
            OutboundBridge.schedulePostTransaction(event, session);
            return;
        }
        int kind = kind(spawn.getEntityType());
        if (kind == 0) {
            if (spawn.getEntityType() == EntityTypes.FIREWORK_ROCKET) {
                session.lastRocket = spawn.getEntityId();
            }
            return;
        }
        Vector3d at = spawn.getPosition();
        sink.serverEntitySpawn(now, spawn.getEntityId(), kind, at.getX(), at.getY(), at.getZ());
        if (kind != -1) {
            session.bodySizes.spawned(sink, now, spawn.getEntityId(), spawn.getEntityType(), at, boxes);
        }
        if (kind < ConnectionEvents.SPAWN_OTHER) {
            OutboundBridge.schedulePostTransaction(event, session);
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
                || type == EntityTypes.SMALL_FIREBALL || type == EntityTypes.WITHER_SKULL
                ? ConnectionEvents.SPAWN_OTHER : 0;
    }

    /** Whether the packet, which starts with an entity id, is about a player the client shows or about itself. */
    private static boolean follows(PacketSendEvent event, Session session) {
        // -1 once another listener has read the packet: then its wrapper decodes for free.
        int id = EspShield.peekEntityId(event);
        return id == -1 || id == session.context().selfEntityId() || session.context().entities().get(id) != null;
    }

    /** As {@link #follows}, or about another entity that may push the client, or a fireball. */
    private static boolean moves(PacketSendEvent event, Session session) {
        return follows(event, session) || known(session, EspShield.peekEntityId(event));
    }

    private static boolean known(Session session, int id) {
        return session.context().bodies().has(id) || session.context().fireballs().get(id) != null;
    }

    /** Whether the packet, which starts with an entity id, is about a fireball the client shows. */
    static boolean flies(PacketSendEvent event, Session session) {
        if (!session.context().fireballs().any()) {
            return false;
        }
        int id = EspShield.peekEntityId(event);
        return id == -1 || session.context().fireballs().get(id) != null;
    }

    /** A player's or a fireball's move is dated by the client's answer; the others' places only need to be roughly known. */
    private static void moved(PacketSendEvent event, Session session, int id) {
        if (session.context().entities().get(id) != null || session.context().fireballs().get(id) != null) {
            OutboundBridge.schedulePostTransaction(event, session);
        }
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
                if (!known(session, id)) {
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
        if (!known(session, id)) {
            return;
        }
        session.sink().serverEntityDelta(now, id, dx, dy, dz, onGround);
        moved(event, session, id);
    }

    /**
     * 26.3+: as {@link #move}, with the on-ground in the first bit of a VarInt that also counts the steps: each its ticks
     * and its move from the one before, or none and one move for the type's update interval.
     */
    private void steppedMove(PacketSendEvent event, Session session, long now, boolean rotates) {
        if (event.getLastUsedWrapper() != null) {
            unwrap(event, session, now, rotates);
            return;
        }
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int id = ByteBufHelper.readVarInt(buf);
            if (!known(session, id)) {
                return;
            }
            int properties = ByteBufHelper.readVarInt(buf);
            boolean onGround = (properties & 1) != 0;
            int count = properties >>> 1;
            if (count > 0 && Protocols.statesStart(serverProtocol) && ByteBufHelper.readBoolean(buf)) {
                session.sink().serverEntityStartsAtOnce(now, id);
            }
            for (int left = Math.max(1, count); left > 0; left--) {
                if (count > 0) {
                    session.sink().serverEntityStep(now, id, ByteBufHelper.readVarInt(buf), left > 1);
                }
                int dx = ByteBufHelper.readShort(buf);
                int dy = ByteBufHelper.readShort(buf);
                int dz = ByteBufHelper.readShort(buf);
                session.sink().serverEntityDelta(now, id, dx, dy, dz, onGround);
            }
            moved(event, session, id);
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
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
        if (!known(session, id)) {
            return;
        }
        if (delta instanceof SteppedVecDelta) {
            List<SteppedVecDelta.DeltaStep> path = ((SteppedVecDelta) delta).getSteps();
            if (((SteppedVecDelta) delta).isStartImmediately()) {
                session.sink().serverEntityStartsAtOnce(now, id);
            }
            for (int i = 0; i < path.size(); i++) {
                SteppedVecDelta.DeltaStep step = path.get(i);
                session.sink().serverEntityStep(now, id, step.ticks(), i < path.size() - 1);
                session.sink().serverEntityDelta(now, id, step.dxRaw(), step.dyRaw(), step.dzRaw(), onGround);
            }
        } else if (delta instanceof LinearVecDelta) {
            LinearVecDelta line = (LinearVecDelta) delta;
            session.sink().serverEntityDelta(now, id, line.dxRaw(), line.dyRaw(), line.dzRaw(), onGround);
        }
        moved(event, session, id);
    }

    private void sync(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerEntityPositionSync sync = new WrapperPlayServerEntityPositionSync(event);
        if (steps && sync.getPosition() instanceof SteppedPositionPath) {
            if (((SteppedPositionPath) sync.getPosition()).isStartImmediately()) {
                session.sink().serverEntityStartsAtOnce(now, sync.getId());
            }
            path(session.sink(), now, sync, ((SteppedPositionPath) sync.getPosition()).getSteps());
        } else {
            Vector3d to = sync.getValues().getPosition();
            session.sink().serverEntityPosition(now, sync.getId(), to.getX(), to.getY(), to.getZ(), true, sync.isOnGround());
        }
        moved(event, session, sync.getId());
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
        int relative = base ? 0 : teleport.getRelativeFlags().getFullMask();
        int id = teleport.getEntityId();
        double[] from = session.bodySizes.at;
        if (!session.context().bodies().place(id, from)
                && ((relative & (RELATIVE_X | RELATIVE_Y | RELATIVE_Z)) != 0 || !known(session, id))) {
            return; // a fireball flies on from where only its client knows it
        }
        x += (relative & RELATIVE_X) != 0 ? from[0] : 0.0D;
        y += (relative & RELATIVE_Y) != 0 ? from[1] : 0.0D;
        z += (relative & RELATIVE_Z) != 0 ? from[2] : 0.0D;
        session.sink().serverEntityPosition(now, id, x, y, z, base, teleport.isOnGround());
        moved(event, session, id);
    }

    private static void metadata(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(event);
        boolean self = metadata.getEntityId() == session.context().selfEntityId();
        for (EntityData<?> data : metadata.getEntityMetadata()) {
            if (data.getIndex() == POSE_INDEX && data.getValue() instanceof EntityPose) {
                session.sink().serverEntityPose(now, metadata.getEntityId(), ((EntityPose) data.getValue()).getId(POSE_IDS));
                OutboundBridge.schedulePostTransaction(event, session);
            } else if (self) {
                ModernOwnPlayer.metadata(event, session, data, now);
            }
        }
    }

    /** Right behind the spawn of a rocket: whether it carries the client's own glide. */
    private static void rocket(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(event);
        for (EntityData<?> data : metadata.getEntityMetadata()) {
            if (data.getIndex() == ROCKET_TARGET_INDEX && data.getValue() instanceof Optional && ((Optional<?>) data.getValue())
                    .filter(target -> target.equals(session.context().selfEntityId())).isPresent()) {
                session.sink().serverRocket(now, metadata.getEntityId());
                OutboundBridge.schedulePostTransaction(event, session);
            }
        }
    }

    /** A slime's, or a phantom's. */
    private static void size(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(event);
        for (EntityData<?> data : metadata.getEntityMetadata()) {
            if (data.getValue() instanceof Integer) {
                session.bodySizes.resized(session.context(), session.sink(), now, metadata.getEntityId(), data.getIndex(),
                        (Integer) data.getValue());
            }
        }
    }

    private static void attributes(PacketSendEvent event, Session session, long now) {
        WrapperPlayServerUpdateAttributes attributes = new WrapperPlayServerUpdateAttributes(event);
        if (attributes.getEntityId() == session.context().selfEntityId()) {
            ModernOwnPlayer.attributes(event, session, attributes.getProperties(), now);
            return;
        }
        for (WrapperPlayServerUpdateAttributes.Property p : attributes.getProperties()) {
            if (p.getAttribute() == Attributes.SCALE) {
                session.sink().serverEntityAttribute(now, attributes.getEntityId(), ConnectionEvents.ATTRIBUTE_SCALE,
                        p.calcValue());
                moved(event, session, attributes.getEntityId());
            }
        }
    }
}
