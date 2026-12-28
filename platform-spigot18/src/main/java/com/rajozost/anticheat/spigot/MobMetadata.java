package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/** What a mob's metadata from a 1.8 server says of its box: a slime's size, and whether it is a baby. */
final class MobMetadata {

    private MobMetadata() {
    }

    /** Right after the {@code serverSpawnMob} of {@code spawn}. */
    static void spawned(ConnectionEvents sink, long now, WrapperPlayServerSpawnLivingEntity spawn) {
        int type = spawn.getEntityType().getLegacyId(ClientVersion.V_1_8);
        int index = index(type);
        if (index >= 0) {
            int value = WatcherBytes.find(spawn.getEntityMetadata(), index);
            if (MobSizes.slime(type) || baby(type, value)) {
                tell(sink, now, spawn.getEntityId(), type, value);
            }
        }
    }

    /** The {@code S1C} of a tracked mob; false if it says nothing of the box. */
    static boolean changed(ConnectionEvents sink, long now, TrackedPlayer mob, PacketSendEvent event, Object used) {
        int index = index(mob.mobType());
        return index >= 0
                && tell(sink, now, mob.entityId(), mob.mobType(), WatcherBytes.of(event, used, index));
    }

    private static int index(int type) {
        return MobSizes.slime(type) ? WatcherBytes.SLIME_SIZE
                : MobSizes.animal(type) || MobSizes.zombie(type) ? WatcherBytes.BABY : -1;
    }

    /** {@code value}: the byte, 0-255, or -1 if it was not in the packet. */
    private static boolean tell(ConnectionEvents sink, long now, int id, int type, int value) {
        if (value < 0) {
            return false;
        }
        if (MobSizes.slime(type)) {
            sink.serverSlimeSize(now, id, (byte) value);
        } else {
            sink.serverMobBaby(now, id, baby(type, value));
        }
        return true;
    }

    static boolean baby(int type, int value) {
        return value >= 0 && (MobSizes.zombie(type) ? value != 0 : (byte) value < 0);
    }
}
