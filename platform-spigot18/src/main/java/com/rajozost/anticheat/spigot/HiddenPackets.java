package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.shield.HiddenPlayers;
import io.netty.buffer.ByteBuf;

import java.util.EnumSet;

/**
 * Keeps back what the server says about the players a client is not told of ({@link HiddenPlayers}, {@link
 * SightService}), before anything else reads the packet: to the core they do not exist either. Network thread.
 */
final class HiddenPackets {

    private static final boolean[] NAMES = new boolean[Server.values().length];

    static {
        for (Server type : EnumSet.of(Server.SPAWN_PLAYER, Server.SPAWN_ENTITY, Server.DESTROY_ENTITIES, Server.SPAWN_LIVING_ENTITY,
                Server.ENTITY_MOVEMENT, Server.ENTITY_RELATIVE_MOVE, Server.ENTITY_RELATIVE_MOVE_AND_ROTATION, Server.ENTITY_ROTATION, Server.ENTITY_TELEPORT,
                Server.ENTITY_POSITION_SYNC, Server.ENTITY_HEAD_LOOK, Server.ENTITY_VELOCITY, Server.ENTITY_METADATA, Server.ENTITY_EQUIPMENT, Server.ENTITY_EFFECT,
                Server.REMOVE_ENTITY_EFFECT, Server.ENTITY_ANIMATION, Server.UPDATE_ATTRIBUTES, Server.USE_BED, Server.HURT_ANIMATION, Server.DAMAGE_EVENT,
                Server.ENTITY_STATUS, Server.ATTACH_ENTITY, Server.COLLECT_ITEM)) {
            NAMES[type.ordinal()] = true;
        }
    }

    private HiddenPackets() {
    }

    /** Whether {@link #keepsBack} may keep back a packet of this type. */
    static boolean names(Server type) {
        return NAMES[type.ordinal()];
    }

    /** True if the packet is about a hidden player and is not sent. */
    static boolean keepsBack(PacketSendEvent event, PacketTypeCommon type, HiddenPlayers hidden) {
        if (!hidden.any() || !(type instanceof Server) || !hides(event, (Server) type, hidden)) {
            return false;
        }
        event.setCancelled(true);
        return true;
    }

    private static boolean hides(PacketSendEvent event, Server type, HiddenPlayers hidden) {
        switch (type) {
            case SPAWN_PLAYER: // up to 1.20.1
            case SPAWN_ENTITY:
                return spawnKept(event, type, hidden);
            case DESTROY_ENTITIES: {
                // The client has none of these: only a cheat would learn something from it.
                for (int id : new WrapperPlayServerDestroyEntities(event).getEntityIds()) {
                    if (!hidden.hides(id)) {
                        return false;
                    }
                }
                return true;
            }
            case ENTITY_STATUS:
                return event.getLastUsedWrapper() == null && hidden.hides(integer(event, 0));
            case ATTACH_ENTITY:
                return event.getLastUsedWrapper() == null
                        && (hidden.hides(integer(event, 0)) || hidden.hides(integer(event, 4)));
            case COLLECT_ITEM:
                // Without its collector the client lets the item fly to its own player.
                return event.getLastUsedWrapper() == null && hidden.hides(secondId((ByteBuf) event.getByteBuf()));
            default:
                return names(type) && hidden.hides(EspShield.peekEntityId(event));
        }
    }

    private static boolean spawnKept(PacketSendEvent event, Server type, HiddenPlayers hidden) {
        int id = EspShield.peekEntityId(event);
        if (!hidden.hides(id)) {
            return false;
        }
        if (!hidden.spawns(id)) {
            return true;
        }
        if (hidden.placed() && type == Server.SPAWN_PLAYER) {
            WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
            spawn.setPosition(new Vector3d(hidden.x() / 32.0D, hidden.y() / 32.0D, hidden.z() / 32.0D));
            event.markForReEncode(true);
        }
        return false;
    }

    private static int integer(PacketSendEvent event, int offset) {
        ByteBuf in = (ByteBuf) event.getByteBuf();
        return in.readableBytes() < offset + 4 ? -1 : in.getInt(in.readerIndex() + offset);
    }

    /** The second of two leading var-ints. */
    private static int secondId(ByteBuf in) {
        int start = in.readerIndex();
        try {
            ByteBufHelper.readVarInt(in);
            return ByteBufHelper.readVarInt(in);
        } finally {
            in.readerIndex(start);
        }
    }
}
