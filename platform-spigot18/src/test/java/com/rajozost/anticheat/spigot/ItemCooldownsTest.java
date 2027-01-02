package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCooldown;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import org.junit.jupiter.api.Test;

/** A golden apple on cooldown: its use is sent and not started, until the client knows that the cooldown is over. */
class ItemCooldownsTest {

    private ModernWire wire;
    private int kind;

    @Test
    void theUseOfAnItemThatMayBeOnCooldownIsNotSure() {
        for (int server : new int[]{Protocols.V1_20, Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_2,
            Protocols.V1_21_11}) {
            PacketEventsForTests.install();
            wire = new ModernWire(server, server, 1, violation -> { });
            wire.session.recorders.setTraceSink(new NoOpConnectionEvents() {
                @Override
                public void traceItemUse(long nanos, int k) {
                    kind = k;
                }
            });
            wire.engine.use = ConnectionEvents.USE_CONSUME;
            wire.engine.mainHand = 322;
            answered(1);
            uses(ConnectionEvents.USE_CONSUME, server);
            cooldown(ItemTypes.GOLDEN_APPLE, server, 60);
            uses(ConnectionEvents.USE_HELD, server);
            answered(2);
            uses(ConnectionEvents.USE_HELD, server);
            cooldown(ItemTypes.ENDER_PEARL, server, 20);
            cooldown(ItemTypes.GOLDEN_APPLE, server, 60);
            cooldown(ItemTypes.GOLDEN_APPLE, server, 0);
            answered(3);
            uses(ConnectionEvents.USE_HELD, server);
            cooldown(ItemTypes.ENDER_PEARL, server, 0);
            uses(ConnectionEvents.USE_HELD, server);
            answered(4);
            uses(ConnectionEvents.USE_CONSUME, server);
            wire.engine.use = ConnectionEvents.USE_NONE;
            cooldown(ItemTypes.GOLDEN_APPLE, server, 60);
            uses(ConnectionEvents.USE_NONE, server);
        }
    }

    private void cooldown(ItemType item, int server, int ticks) {
        wire.send(server >= Protocols.V1_21_2
                ? new WrapperPlayServerSetCooldown(new ResourceLocation(item.getName().toString()), ticks)
                : new WrapperPlayServerSetCooldown(item, ticks), 1L);
    }

    private void answered(int id) {
        wire.session.packets.pings.make((short) (-id));
        wire.send(new WrapperPlayServerPing(-id), 1L);
        wire.receive(PacketType.Play.Client.PONG, 1L, b -> b.writeInt(-id));
    }

    private void uses(int expected, int server) {
        kind = ConnectionEvents.USE_UNKNOWN;
        wire.receive(PacketType.Play.Client.USE_ITEM, 1L, b -> {
            ByteBufHelper.writeVarInt(b, 0);
            ByteBufHelper.writeVarInt(b, 1);
            if (server >= Protocols.V1_21) {
                b.writeFloat(0.0F);
                b.writeFloat(0.0F);
            }
        });
        assertEquals(expected, kind, "server " + server);
    }
}
