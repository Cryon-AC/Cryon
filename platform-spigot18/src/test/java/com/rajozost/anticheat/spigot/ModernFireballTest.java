package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerProjectilePower;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the core gets of the fireballs a modern server shows. */
class ModernFireballTest {

    private static final int BALL = 40;
    private static final int SKULL = 41;
    private static final int STRANGER = 42;

    @Test
    void aFireballsFlightIsTold() {
        for (int server : new int[]{Protocols.V1_20_5, Protocols.V1_21_11}) {
            List<String> got = new ArrayList<>();
            ModernWire wire = wire(server, got);
            spawn(wire, EntityTypes.FIREBALL, BALL);
            spawn(wire, EntityTypes.WITHER_SKULL, SKULL);
            wire.send(new WrapperPlayServerProjectilePower(BALL, 0.25D, 0.5D, 0.75D), 2L);
            wire.send(new WrapperPlayServerProjectilePower(STRANGER, 0.25D, 0.5D, 0.75D), 2L);
            speed(wire, BALL);
            speed(wire, STRANGER);
            boolean vector = server < Protocols.V1_21;
            assertEquals(Arrays.asList("spawn 40 63 1.5 80.0 -3.5", "spawn 41 66 1.5 80.0 -3.5",
                    vector ? "power 40 0.25 0.50 0.75" : "power 40 0.25 0.00 0.00", "motion 40 1.00 0.00 -1.00"), got);
        }
    }

    private static ModernWire wire(int protocol, List<String> got) {
        PacketEventsForTests.install();
        ModernWire wire = new ModernWire(protocol, protocol, 1, violation -> { });
        wire.session.recorders.setTraceSink(new NoOpConnectionEvents() {
            @Override
            public void serverSpawnFireball(long nanos, int id, int type, double x, double y, double z, double speedX,
                                            double speedY, double speedZ) {
                got.add("spawn " + id + ' ' + type + ' ' + x + ' ' + y + ' ' + z);
            }

            @Override
            public void serverFireballMotion(long nanos, int id, boolean power, double x, double y, double z) {
                got.add((power ? "power " : "motion ") + id + String.format(Locale.ROOT, " %.2f %.2f %.2f", x, y, z));
            }
        });
        return wire;
    }

    private static void spawn(ModernWire wire, EntityType type, int id) {
        wire.send(new WrapperPlayServerSpawnEntity(id, new UUID(1L, id), type,
                new Location(1.5D, 80.0D, -3.5D, 0.0F, 0.0F), 0.0F, 0, new Vector3d(0.0D, 0.0D, 0.0D)), 1L);
    }

    private static void speed(ModernWire wire, int id) {
        wire.send(PacketType.Play.Server.ENTITY_VELOCITY, 3L, b -> {
            ByteBufHelper.writeVarInt(b, id);
            ModernEncoder.velocity(b, new Vector3d(1.0D, 0.0D, -1.0D), wire.serverProtocol);
        }, null);
    }
}
