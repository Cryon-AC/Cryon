package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import java.util.HashMap;
import java.util.Map;

/** The spawns of a modern server: players, end crystals, fireballs and what else a player can hit. */
final class ModernSpawns {

    private final EntityBoxes boxes;
    private final VehicleTypes vehicles;
    /** What {@link ConnectionEvents#serverSpawnFireball} calls the fireballs that can be picked, or not, as on 1.8. */
    private final Map<EntityType, Integer> fireballs = new HashMap<>();

    ModernSpawns(int serverProtocol, ServerEngine engine) {
        this.boxes = new EntityBoxes(serverProtocol, engine.entitySizes());
        this.vehicles = new VehicleTypes(serverProtocol, engine.entitySizes());
        fireball(engine, EntityTypes.FIREBALL, Fireballs.LARGE);
        fireball(engine, EntityTypes.SMALL_FIREBALL, Fireballs.SMALL);
        fireball(engine, EntityTypes.WITHER_SKULL, Fireballs.WITHER_SKULL);
    }

    private void fireball(ServerEngine engine, EntityType type, int kind) {
        if (engine.picksProjectile(type.getName().toString()) == (kind == Fireballs.LARGE)) {
            fireballs.put(type, kind);
        }
    }

    /** Up to 1.20.1 the server has a packet of its own for the other players. */
    static void player(PacketSendEvent event, Session session, ConnectionEvents sink, long now) {
        WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
        Vector3d at = spawn.getPosition();
        sink.serverEntitySpawn(now, spawn.getEntityId(), -1, at.getX(), at.getY(), at.getZ());
        OutboundBridge.schedulePostTransaction(event, session);
    }

    void spawn(PacketSendEvent event, Session session, ConnectionEvents sink, long now) {
        WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(event);
        Vector3d at = spawn.getPosition();
        Integer fireball = fireballs.get(spawn.getEntityType());
        if (fireball != null) {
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
            } else if (spawn.getEntityType() == EntityTypes.FISHING_BOBBER) {
                session.hooks.spawned(spawn.getEntityId());
            }
            return;
        }
        session.vehicles.spawned(spawn.getEntityId(), vehicles.of(spawn.getEntityType()));
        sink.serverEntitySpawn(now, spawn.getEntityId(), kind, at.getX(), at.getY(), at.getZ());
        if (kind != -1) {
            session.bodySizes.spawned(sink, now, spawn.getEntityId(), spawn.getEntityType(), at, boxes,
                    session.context().protocol());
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
}
