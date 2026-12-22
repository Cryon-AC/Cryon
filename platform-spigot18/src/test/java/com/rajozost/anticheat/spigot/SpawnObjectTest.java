package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The raw read of a 1.8 {@code S0E SpawnObject}. */
class SpawnObjectTest {

    private static ByteBuf packet(int type, int... idBytes) {
        ByteBuf buf = Unpooled.buffer();
        buf.writeByte(0x0E); // Already read: the packet id.
        for (int b : idBytes) {
            buf.writeByte(b);
        }
        buf.writeByte(type).writeInt(3 * 32 + 16).writeInt(64 * 32).writeInt(-48).writeByte(0).writeByte(0).writeInt(0);
        buf.readByte();
        return buf;
    }

    private static PlayerContext context() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0L, 774);
        ctx.setTrackMobs(false);
        return ctx;
    }

    @Test
    void readsAnEndCrystalAndLeavesTheBufferAlone() {
        PlayerContext ctx = context();
        ByteBuf buf = packet(ConnectionEvents.OBJECT_ENDER_CRYSTAL, 0xAC, 0x02);
        assertTrue(OutboundBridge.spawnObject(buf, true, ctx, 1L));
        assertEquals(1, buf.readerIndex());
        assertEquals(1, ctx.mobs().size());
        assertEquals(112, ctx.mobs().get(300).serverFixedX());
        assertEquals(64 * 32, ctx.mobs().get(300).serverFixedY());
        assertEquals(-48, ctx.mobs().get(300).serverFixedZ());
    }

    @Test
    void otherObjectsAreSkipped() {
        PlayerContext ctx = context();
        // A dropped item (2), an armor stand (78), and a crystal before a 1.8 client.
        assertFalse(OutboundBridge.spawnObject(packet(2, 0x05), true, ctx, 1L));
        assertFalse(OutboundBridge.spawnObject(packet(78, 0xFF, 0xFF, 0xFF, 0xFF, 0x07), true, ctx, 1L));
        assertFalse(OutboundBridge.spawnObject(packet(ConnectionEvents.OBJECT_ENDER_CRYSTAL, 0x05), false, ctx, 1L));
        assertEquals(0, ctx.mobs().size());
    }

    /** The speed shorts follow the data int only when that is above 0 (a fireball with a shooter). */
    @Test
    void readsAFireballWithAndWithoutSpeed() {
        long[] got = new long[9];
        ConnectionEvents ctx = (ConnectionEvents) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    assertEquals("serverSpawnObject", method.getName());
                    for (int i = 0; i < got.length; i++) {
                        got[i] = ((Number) args[i]).longValue();
                    }
                    return null;
                });
        assertTrue(OutboundBridge.spawnObject(packet(63, 0x05), false, ctx, 1L));
        assertArrayEquals(new long[]{1, 5, 63, 112, 2048, -48, 0, 0, 0}, got);
        ByteBuf shot = packet(64, 0x06);
        shot.setInt(shot.writerIndex() - 4, 9);
        shot.writeShort(-800).writeShort(3).writeShort(400);
        assertTrue(OutboundBridge.spawnObject(shot, false, ctx, 2L));
        assertArrayEquals(new long[]{2, 6, 64, 112, 2048, -48, -800, 3, 400}, got);
    }
}
