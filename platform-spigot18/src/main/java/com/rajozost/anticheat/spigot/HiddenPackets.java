package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.shield.HiddenPlayers;
import io.netty.buffer.ByteBuf;

/**
 * Keeps back what a 1.8.8 server says about the players a client is not told of ({@link HiddenPlayers}, {@link
 * SightService}), before anything else reads the packet: to the core they do not exist either. Network thread.
 */
final class HiddenPackets {

    private HiddenPackets() {
    }

    /** True if the packet is about a hidden player and is not sent. */
    static boolean keepsBack(PacketSendEvent event, PacketTypeCommon type, HiddenPlayers hidden) {
        if (!hidden.any() || !(type instanceof PacketType.Play.Server) || !hides(event, (PacketType.Play.Server) type, hidden)) {
            return false;
        }
        event.setCancelled(true);
        return true;
    }

    private static boolean hides(PacketSendEvent event, PacketType.Play.Server type, HiddenPlayers hidden) {
        switch (type) {
            case SPAWN_PLAYER: {
                WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
                if (!hidden.hides(spawn.getEntityId())) {
                    return false;
                }
                if (!hidden.spawns(spawn.getEntityId())) {
                    return true;
                }
                spawn.setPosition(new Vector3d(hidden.x() / 32.0D, hidden.y() / 32.0D, hidden.z() / 32.0D));
                event.markForReEncode(true);
                return false;
            }
            case DESTROY_ENTITIES: {
                // The client has none of these: only a cheat would learn something from it.
                for (int id : new WrapperPlayServerDestroyEntities(event).getEntityIds()) {
                    if (!hidden.hides(id)) {
                        return false;
                    }
                }
                return true;
            }
            case SPAWN_LIVING_ENTITY:
            case SPAWN_ENTITY:
            case ENTITY_MOVEMENT:
            case ENTITY_RELATIVE_MOVE:
            case ENTITY_RELATIVE_MOVE_AND_ROTATION:
            case ENTITY_ROTATION:
            case ENTITY_TELEPORT:
            case ENTITY_HEAD_LOOK:
            case ENTITY_VELOCITY:
            case ENTITY_METADATA:
            case ENTITY_EQUIPMENT:
            case ENTITY_EFFECT:
            case REMOVE_ENTITY_EFFECT:
            case ENTITY_ANIMATION:
            case UPDATE_ATTRIBUTES:
            case USE_BED:
                return hidden.hides(EspShield.peekEntityId(event));
            case ENTITY_STATUS:
                return event.getLastUsedWrapper() == null && hidden.hides(integer(event, 0));
            case ATTACH_ENTITY:
                return event.getLastUsedWrapper() == null
                        && (hidden.hides(integer(event, 0)) || hidden.hides(integer(event, 4)));
            case COLLECT_ITEM:
                // Without its collector the client lets the item fly to its own player.
                return event.getLastUsedWrapper() == null && hidden.hides(secondId((ByteBuf) event.getByteBuf()));
            default:
                return false;
        }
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
