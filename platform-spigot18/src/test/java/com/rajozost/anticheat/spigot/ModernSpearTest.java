package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import com.rajozost.anticheat.spigot.engine.NumericItemIds;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the core gets of a spear that leaves the hand and of its stab. */
class ModernSpearTest {

    private static final int STAB = 7;

    @Test
    void aSpearLeavingTheHandAndItsStabAreTold() {
        PacketEventsForTests.install();
        ModernWire wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 1, violation -> { });
        List<String> got = new ArrayList<>();
        wire.session.recorders.setTraceSink(new NoOpConnectionEvents() {
            @Override
            public void traceUsedItem(long nanos, int itemId, int data) {
                got.add("item " + itemId);
            }

            @Override
            public void clientHeldItemChange(long nanos, int slot) {
                got.add("slot " + slot);
            }

            @Override
            public void clientHiddenAttack(long nanos, int entityId) {
                got.add("hidden attack " + entityId);
            }
        });
        wire.engine.mainHand = NumericItemIds.of("iron_spear");
        wire.receive(PacketType.Play.Client.PLAYER_DIGGING, 1L, b -> {
            ByteBufHelper.writeVarInt(b, STAB);
            b.writeLong(0L);
            b.writeByte(0);
            ByteBufHelper.writeVarInt(b, 1);
        });
        wire.receive(PacketType.Play.Client.HELD_ITEM_CHANGE, 2L, b -> b.writeShort(4));
        assertEquals(Arrays.asList("hidden attack " + ConnectionEvents.STAB, "item " + ConnectionEvents.ITEM_SPEAR,
                "item " + ConnectionEvents.ITEM_SPEAR, "slot 4"), got);
    }
}
