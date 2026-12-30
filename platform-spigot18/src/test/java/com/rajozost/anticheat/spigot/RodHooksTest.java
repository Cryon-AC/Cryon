package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Of the fishing rods reeled in around a player, only those whose hook holds it pull it. */
class RodHooksTest {

    private static final int HOOK = 50;
    private static final int OTHER = 51;
    private static final int COW = 52;

    private final List<Long> pulls = new ArrayList<>();
    private ModernWire wire;

    @Test
    void onlyAHookThatHoldsThePlayerPullsIt() {
        for (int server : new int[]{Protocols.V1_20, Protocols.V1_20_5, Protocols.V1_21_11}) {
            PacketEventsForTests.install();
            pulls.clear();
            wire = new ModernWire(server, server, 1, violation -> { });
            wire.session.recorders.setTraceSink(new NoOpConnectionEvents() {
                @Override
                public void serverRodPull(long nanos) {
                    pulls.add(nanos);
                }
            });
            int self = wire.session.context().selfEntityId();
            spawn(EntityTypes.FISHING_BOBBER, HOOK);
            spawn(EntityTypes.FISHING_BOBBER, OTHER);
            spawn(EntityTypes.COW, COW);
            reel(HOOK, 2L);
            holds(HOOK, self);
            holds(OTHER, COW);
            holds(COW, self);
            reel(HOOK, 3L);
            reel(OTHER, 4L);
            reel(COW, 5L);
            wire.send(new WrapperPlayServerEntityStatus(HOOK, 30), 6L);
            reel(HOOK, 7L);
            holds(HOOK, -1);
            reel(HOOK, 8L);
            holds(HOOK, self);
            spawn(EntityTypes.FISHING_BOBBER, HOOK);
            reel(HOOK, 9L);
            assertEquals(Arrays.asList(3L, 7L), pulls, "server " + server);
        }
    }

    private void spawn(EntityType type, int id) {
        wire.send(new WrapperPlayServerSpawnEntity(id, new UUID(1L, id), type,
                new Location(1.5D, 80.0D, -3.5D, 0.0F, 0.0F), 0.0F, 0, new Vector3d(0.0D, 0.0D, 0.0D)), 1L);
    }

    private void holds(int hook, int entity) {
        wire.send(new WrapperPlayServerEntityMetadata(hook,
                Collections.singletonList(new EntityData<>(8, EntityDataTypes.INT, entity + 1))), 1L);
    }

    private void reel(int hook, long nanos) {
        wire.send(new WrapperPlayServerEntityStatus(hook, 31), nanos);
    }
}
