package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3i;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.core.movement.BlockStates;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The raw read of a 1.8 {@code S0E SpawnObject} and {@code S10 SpawnPainting}. */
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
        return ctx;
    }

    @Test
    void readsAnEndCrystalAndLeavesTheBufferAlone() {
        PlayerContext ctx = context();
        ByteBuf buf = packet(ConnectionEvents.OBJECT_ENDER_CRYSTAL, 0xAC, 0x02);
        assertTrue(ObjectSpawns.spawn(buf, true, ctx, 1L));
        assertEquals(1, buf.readerIndex());
        assertEquals(1, ctx.mobs().size());
        assertEquals(112, ctx.mobs().get(300).serverFixedX());
        assertEquals(64 * 32, ctx.mobs().get(300).serverFixedY());
        assertEquals(-48, ctx.mobs().get(300).serverFixedZ());
    }

    /** Red sand (12:1) at 3, 64, -2: the client's own block there may be gone from then on. */
    @Test
    void aFallingBlockIsToldToTheClientsOwnBlocks() {
        int sand = 12 << 4 | 1;
        char[] section = new char[4096];
        Arrays.fill(section, (char) sand);
        for (int type : new int[] {2, 70}) {
            WorldBlocks world = new WorldBlocks(new WorldBlocks.Source() {
                @Override
                public char[] section(int x, int y, int z) {
                    return section;
                }

                @Override
                public int unsent(int x, int y, int z, short[] out) {
                    return 0;
                }
            }, -1);
            world.near(3, 64, -2);
            PlayerBlocks own = new PlayerBlocks(world);
            own.tickBegins(0, 0L);
            ByteBuf buf = packet(type, 0xAC, 0x02);
            buf.setInt(buf.writerIndex() - 4, 12 | 1 << 12);
            ObjectSpawns.fallingBlock(buf, own, 0L, 1L);
            assertEquals(1, buf.readerIndex());
            own.tickBegins(1, 1L);
            own.flying(0.0F, 0.0F, 10L);
            world.harvest(0, !own.take(world));
            own.drain(world);
            assertEquals(type == 70, BlockStates.twoStates(own.state(3, 64, -2, 0L, 5L)));
            assertEquals(sand, own.exact(4, 64, -2, 0L, 5L));
        }
    }

    @Test
    void otherObjectsAreOnlyKnownByTheirId() {
        PlayerContext ctx = context();
        // A dropped item (2), which no player can hit, and an armor stand (78) and a crystal before a 1.8 client.
        assertFalse(ObjectSpawns.spawn(packet(2, 0x05), true, ctx, 1L));
        assertFalse(ctx.otherTargets().mayHave(5, 0L));
        assertFalse(ObjectSpawns.spawn(packet(78, 0xFF, 0xFF, 0xFF, 0xFF, 0x07), true, ctx, 1L));
        assertTrue(ctx.otherTargets().mayHave(Integer.MAX_VALUE, 0L));
        PlayerContext old = new PlayerContext(UUID.randomUUID(), "t");
        assertFalse(ObjectSpawns.spawn(packet(ConnectionEvents.OBJECT_ENDER_CRYSTAL, 0x05), false, old, 1L));
        assertTrue(old.otherTargets().mayHave(5, 0L));
        assertEquals(0, ctx.mobs().size() + old.mobs().size());
    }

    /** On a modern server every type a player can hit is known, the rest is left out. */
    @Test
    void modernServersReportWhatAPlayerCanHit() {
        PacketEventsForTests.install();
        for (EntityType type : new EntityType[] {EntityTypes.ZOMBIE, EntityTypes.SQUID,
                EntityTypes.ARMOR_STAND, EntityTypes.OAK_BOAT, EntityTypes.OAK_CHEST_BOAT, EntityTypes.CHEST_MINECART,
                EntityTypes.GLOW_ITEM_FRAME, EntityTypes.PAINTING, EntityTypes.INTERACTION}) {
            assertEquals(ConnectionEvents.SPAWN_OTHER, ModernSpawns.kind(type), type.getName().toString());
        }
        for (EntityType type : new EntityType[] {EntityTypes.ITEM, EntityTypes.ARROW, EntityTypes.EXPERIENCE_ORB}) {
            assertEquals(0, ModernSpawns.kind(type), type.getName().toString());
        }
        assertEquals(ConnectionEvents.SPAWN_DRAGON, ModernSpawns.kind(EntityTypes.ENDER_DRAGON));
        assertEquals(-1, ModernSpawns.kind(EntityTypes.PLAYER));
    }

    /** What reaches the core as {@code serverSpawnHanging}. */
    private static long[] hanging(Consumer<ConnectionEvents> read) {
        long[] got = new long[8];
        read.accept((ConnectionEvents) Proxy.newProxyInstance(SpawnObjectTest.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    assertEquals("serverSpawnHanging", method.getName());
                    for (int i = 0; i < got.length; i++) {
                        got[i] = ((Number) args[i]).longValue();
                    }
                    return null;
                }));
        return got;
    }

    @Test
    void readsAnItemFrame() {
        ByteBuf buf = packet(71, 0x05);
        buf.setInt(3, -7 * 32).setInt(buf.writerIndex() - 4, 3);
        assertArrayEquals(new long[]{1, 5, 0, 0, -7, 64, -2, 3},
                hanging(sink -> assertTrue(ObjectSpawns.spawn(buf, false, sink, 1L))));
        assertEquals(1, buf.readerIndex());
    }

    /** The picture's name, its block (x 26 bits, y 12, z 26) and facing. */
    @Test
    void readsAPainting() {
        assertArrayEquals(new long[]{4, 300, 2, 2, -1234, 64, 777, 1}, painting("SkullAndRoses", -1234, 64, 777, 1));
        assertArrayEquals(new long[]{4, 300, 4, 3, 30_000, 255, -30_000, 2},
                painting("DonkeyKong", 30_000, 255, -30_000, 2));
        assertArrayEquals(new long[]{4, 300, -1, -1, 0, 0, 0, 0}, painting("Plugin", 0, 0, 0, 0));
    }

    private static long[] painting(String title, int x, int y, int z, int facing) {
        ByteBuf buf = Unpooled.buffer();
        buf.writeByte(0x10).writeByte(0xAC).writeByte(0x02).writeByte(title.length());
        buf.writeBytes(title.getBytes(StandardCharsets.UTF_8));
        buf.writeLong(new Vector3i(x, y, z)
                .getSerializedPosition(ServerVersion.V_1_8_8));
        buf.writeByte(facing);
        buf.readByte();
        long[] got = hanging(sink -> HangingSpawns.painting(buf, sink, 4L));
        assertEquals(1, buf.readerIndex());
        return got;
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
        assertTrue(ObjectSpawns.spawn(packet(63, 0x05), false, ctx, 1L));
        assertArrayEquals(new long[]{1, 5, 63, 112, 2048, -48, 0, 0, 0}, got);
        ByteBuf shot = packet(64, 0x06);
        shot.setInt(shot.writerIndex() - 4, 9);
        shot.writeShort(-800).writeShort(3).writeShort(400);
        assertTrue(ObjectSpawns.spawn(shot, false, ctx, 2L));
        assertArrayEquals(new long[]{2, 6, 64, 112, 2048, -48, -800, 3, 400}, got);
    }
}
