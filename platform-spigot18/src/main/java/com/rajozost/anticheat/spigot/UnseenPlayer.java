package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * An invisible player that only one client has ({@link TriggerBait}), in the packets of 1.8.8 and of the modern servers
 * whose players Cryon follows. Nothing of it shows: no body, name tag, shadow or sound, and its line leaves the tab list
 * before a frame is drawn (on a modern server it never enters the list the player sees).
 */
final class UnseenPlayer {

    private static final int FLAGS = 0;
    private static final byte INVISIBLE = 0x20;

    final int entityId;
    private final UserProfile profile;

    /** Main thread. */
    UnseenPlayer() {
        entityId = CopyIdentity.nextEntityId();
        profile = new UserProfile(UUID.randomUUID(), CopyIdentity.randomName(ThreadLocalRandom.current()),
                Collections.emptyList());
    }

    /** Network thread: written, not flushed; {@code server}: the server's release. */
    void show(User user, int server, double x, double y, double z) {
        List<EntityData<?>> data = Collections.singletonList(new EntityData<>(FLAGS, EntityDataTypes.BYTE, INVISIBLE));
        Vector3d at = new Vector3d(x, y, z);
        if (Protocols.newerThan18(server)) {
            user.writePacketSilently(new WrapperPlayServerPlayerInfoUpdate(
                    WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                    new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(profile)));
            // Up to 1.20.1 a player has a spawn packet of its own, and the other one makes none.
            user.writePacketSilently(server < Protocols.V1_20_2
                    ? new WrapperPlayServerSpawnPlayer(entityId, profile.getUUID(), at, 0F, 0F, data)
                    : new WrapperPlayServerSpawnEntity(entityId, Optional.of(profile.getUUID()),
                            EntityTypes.PLAYER, at, 0F, 0F, 0F, 0, Optional.empty()));
            user.writePacketSilently(new WrapperPlayServerEntityMetadata(entityId, data));
            return;
        }
        WrapperPlayServerPlayerInfo.PlayerData line = CopyIdentity.tabLine(profile, 0);
        user.writePacketSilently(new WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.ADD_PLAYER, line));
        user.writePacketSilently(new WrapperPlayServerSpawnPlayer(entityId, profile.getUUID(), at, 0F, 0F, data));
        // The client has taken its profile from the list, and never looks again.
        user.writePacketSilently(new WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER, line));
    }

    /** Network thread. */
    void hide(User user, int server) {
        if (Protocols.newerThan18(server)) {
            user.writePacketSilently(new WrapperPlayServerPlayerInfoRemove(profile.getUUID()));
        }
        user.sendPacketSilently(new WrapperPlayServerDestroyEntities(entityId));
    }
}
