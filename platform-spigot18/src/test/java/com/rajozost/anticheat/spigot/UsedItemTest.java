package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import org.junit.jupiter.api.Test;

/** The server takes an item's components off while it applies its use on a block; the next packet is its own use. */
class UsedItemTest {

    private static final int HALF = ConnectionEvents.USE_PACE + 50;

    private ModernWire wire;
    private int kind;

    @Test
    void theItemIsWhatItWasBeforeItsUseOnABlock() {
        PacketEventsForTests.install();
        wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 1, violation -> { });
        wire.session.recorders.setTraceSink(new NoOpConnectionEvents() {
            @Override
            public void traceItemUse(long nanos, int k) {
                kind = k;
            }
        });
        long tick = 50_000_000L;
        wire.engine.use = HALF;
        usedOnBlock(tick);
        wire.engine.use = ConnectionEvents.USE_HELD; // off
        assertEquals(HALF, used(tick + 1L));
        assertEquals(ConnectionEvents.USE_HELD, used(tick + 2L), "one use per use on a block");

        wire.engine.use = HALF;
        usedOnBlock(3L * tick);
        wire.engine.use = ConnectionEvents.USE_NONE; // another item, ticks later
        assertEquals(ConnectionEvents.USE_NONE, used(5L * tick));
    }

    private void usedOnBlock(long nanos) {
        wire.receive(PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT, nanos, b -> {
            ByteBufHelper.writeVarInt(b, 0);
            b.writeLong(0L);
            ByteBufHelper.writeVarInt(b, 1);
            b.writeFloat(0.5F);
            b.writeFloat(1.0F);
            b.writeFloat(0.5F);
            b.writeBoolean(false);
            b.writeBoolean(false);
            ByteBufHelper.writeVarInt(b, 1);
        });
    }

    private int used(long nanos) {
        kind = ConnectionEvents.USE_UNKNOWN;
        wire.receive(PacketType.Play.Client.USE_ITEM, nanos, b -> {
            ByteBufHelper.writeVarInt(b, 0);
            ByteBufHelper.writeVarInt(b, 1);
            b.writeFloat(0.0F);
            b.writeFloat(0.0F);
        });
        return kind;
    }
}
