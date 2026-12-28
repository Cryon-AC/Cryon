package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.rajozost.anticheat.core.ConnectionEvents;

/** The spawns of a modern server: players, end crystals and what else a player can hit. */
final class ModernSpawns {

    private ModernSpawns() {
    }

    static void spawn(PacketSendEvent event, Session session, ConnectionEvents sink, long now) {
        WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(event);
        int kind = kind(spawn.getEntityType());
        if (kind == 0) {
            return;
        }
        Vector3d at = spawn.getPosition();
        sink.serverEntitySpawn(now, spawn.getEntityId(), kind, at.getX(), at.getY(), at.getZ());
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
                ? ConnectionEvents.SPAWN_OTHER : 0;
    }
}
