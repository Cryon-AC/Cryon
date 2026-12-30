package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.Property;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/** What the tap behind ViaVersion's encoder reads, and that every packet passes it as it is. */
class ViaAttributeTapTest {

    private static final int SELF = 300;

    /** Releases from 1.21 on: the packet's id, and those of mining efficiency, speed, sneaking and water efficiency. */
    private static final int[][] RELEASES = {
            {Protocols.V1_21, 0x75, 19, 21, 25, 30},
            {Protocols.V1_21_2, 0x7C, 19, 21, 25, 31},
            {Protocols.V1_21_4, 0x7C, 19, 21, 25, 31},
            {Protocols.V1_21_5, 0x7C, 19, 21, 25, 31},
            {Protocols.V1_21_6, 0x7C, 20, 22, 26, 32},
            {Protocols.V1_21_6 + 1, 0x7C, 20, 22, 26, 32},
            {Protocols.V1_21_9, 0x81, 20, 22, 26, 32},
            {Protocols.V1_21_11, 0x81, 20, 22, 26, 32},
            {Protocols.V26_1, 0x83, 20, 22, 26, 32},
            {Protocols.V26_2, 0x83, 24, 26, 31, 37},
            {Protocols.V26_3, 0x86, 24, 26, 31, 37},
            {Protocols.V26_4, 0x87, 24, 26, 31, 37}};

    private final List<Property> told = new ArrayList<>();
    /** How many packets were on their way when each was told. */
    private final List<Integer> after = new ArrayList<>();
    private EmbeddedChannel channel;
    private int passed;

    @BeforeAll
    static void packetEvents() {
        PacketEventsForTests.install();
    }

    private ViaAttributeTap tap(int protocol) {
        passed = 0;
        channel = new EmbeddedChannel(new ChannelHandler[]{new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                passed++;
                ctx.write(msg, promise);
            }
        }});
        channel.pipeline().addLast(ViaAttributeTap.VIA_ENCODER, new ChannelOutboundHandlerAdapter());
        ViaAttributeTap tap = new ViaAttributeTap(new ViaAttributeTap.Reader() {
            @Override
            public int self() {
                return SELF;
            }

            @Override
            public void attributes(List<Property> properties) {
                told.addAll(properties);
                after.add(passed);
            }
        }, protocol, Logger.getLogger("test"), "t");
        assertTrue(ViaTaps.add(channel, ViaAttributeTap.VIA_ENCODER, ViaAttributeTap.NAME, tap));
        return tap;
    }

    private static ByteBuf varInt(ByteBuf out, int value) {
        int left = value;
        while ((left & ~0x7F) != 0) {
            out.writeByte(left & 0x7F | 0x80);
            left >>>= 7;
        }
        return out.writeByte(left);
    }

    /** As ViaVersion writes it: each attribute with its base and one modifier of an amount, or none at 0. */
    private static ByteBuf packet(int id, int entity, int[] attributes, double base, String key, double amount) {
        ByteBuf out = Unpooled.buffer();
        varInt(varInt(varInt(out, id), entity), attributes.length);
        for (int attribute : attributes) {
            varInt(out, attribute).writeDouble(base);
            varInt(out, amount == 0.0D ? 0 : 1);
            if (amount != 0.0D) {
                byte[] name = key.getBytes(StandardCharsets.UTF_8);
                varInt(out, name.length).writeBytes(name).writeDouble(amount).writeByte(0);
            }
        }
        return out;
    }

    @Test
    void whatEachReleaseIsToldOfItself() {
        for (int[] release : RELEASES) {
            told.clear();
            after.clear();
            tap(release[0]);
            int[] ids = {release[2], release[3], release[4], release[5]};
            ByteBuf packet = packet(release[1], SELF, ids, 0.5D, "minecraft:enchantment.x", 0.25D);
            channel.writeOutbound(packet);
            assertSame(packet, channel.readOutbound());
            assertEquals(0, packet.readerIndex());
            assertEquals(4, told.size(), "protocol " + release[0]);
            assertSame(Attributes.MINING_EFFICIENCY, told.get(0).getAttribute());
            assertSame(Attributes.MOVEMENT_SPEED, told.get(1).getAttribute());
            assertSame(Attributes.SNEAKING_SPEED, told.get(2).getAttribute());
            assertSame(Attributes.WATER_MOVEMENT_EFFICIENCY, told.get(3).getAttribute());
            assertEquals(0.75D, told.get(2).calcValue());
            assertEquals("enchantment.x", told.get(0).getModifiers().get(0).getName().getKey());
            assertEquals(1, after.get(0), "told once the packet is on its way");
            channel.finish();
        }
    }

    /** Before 1.21 a modifier has a number for a name: creative's reach on a server before 1.20.5. */
    @Test
    void theReachOfA1205Client() {
        tap(Protocols.V1_20_5);
        ByteBuf packet = Unpooled.buffer();
        for (int i : new int[] {0x75, SELF & 0x7F | 0x80, SELF >> 7, 2}) {
            packet.writeByte(i);
        }
        packet.writeByte(6).writeDouble(4.5D).writeByte(1);
        packet.writeLong(1L).writeLong(2L).writeDouble(0.5D).writeByte(0);
        packet.writeByte(7).writeDouble(3.0D).writeByte(0);
        channel.writeOutbound(packet);
        assertSame(packet, channel.readOutbound());
        assertEquals(2, told.size());
        assertSame(Attributes.BLOCK_INTERACTION_RANGE, told.get(0).getAttribute());
        assertEquals(5.0D, told.get(0).calcValue());
        assertSame(Attributes.ENTITY_INTERACTION_RANGE, told.get(1).getAttribute());
        assertEquals(3.0D, told.get(1).calcValue());
        channel.finish();
    }

    @Test
    void anotherEntitysAndOtherPacketsOnlyPass() {
        ViaAttributeTap tap = tap(Protocols.V1_21_11);
        ByteBuf other = packet(0x81, SELF + 1, new int[]{20}, 0.0D, "", 0.0D);
        ByteBuf another = packet(0x80, SELF, new int[]{20}, 0.0D, "", 0.0D);
        ByteBuf tiny = Unpooled.wrappedBuffer(new byte[]{0x01});
        Object notABuffer = "message";
        channel.writeOutbound(other, another, tiny, notABuffer);
        assertSame(other, channel.readOutbound());
        assertSame(another, channel.readOutbound());
        assertSame(tiny, channel.readOutbound());
        assertSame(notABuffer, channel.readOutbound());
        assertTrue(told.isEmpty());
        tap.stop();
        ViaTaps.remove(channel, ViaAttributeTap.NAME, tap);
        assertFalse(channel.pipeline().names().contains(ViaAttributeTap.NAME));
        channel.writeOutbound(packet(0x81, SELF, new int[]{20}, 0.0D, "", 0.0D));
        assertTrue(told.isEmpty());
        channel.finish();
    }

    @Test
    void aPacketItCannotReadStillPasses() {
        Logger.getLogger("test").setUseParentHandlers(false);
        tap(Protocols.V1_21_11);
        ByteBuf cut = packet(0x81, SELF, new int[]{20}, 1.0D, "", 0.0D);
        cut.writerIndex(cut.writerIndex() - 4);
        channel.writeOutbound(cut);
        assertSame(cut, channel.readOutbound());
        assertTrue(told.isEmpty());
        channel.finish();
    }

    @Test
    void onlyWhereViaVersionMakesThem() {
        assertTrue(ViaAttributeTap.wanted(Protocols.V1_21, Protocols.V1_20_5));
        assertTrue(ViaAttributeTap.wanted(Protocols.V26_4, Protocols.V1_20_5));
        assertFalse(ViaAttributeTap.wanted(Protocols.V1_20_5, Protocols.V1_20_5));
        assertFalse(ViaAttributeTap.wanted(Protocols.V1_21_11, Protocols.V1_21));
        assertFalse(ViaAttributeTap.wanted(Protocols.V1_21_11, 47));
        assertTrue(ViaAttributeTap.wanted(Protocols.V1_21_11, Protocols.V1_20));
        assertTrue(ViaAttributeTap.wanted(Protocols.V1_20_5, Protocols.V1_20_3));
        assertFalse(ViaAttributeTap.wanted(Protocols.V1_20_3, Protocols.V1_20));
    }
}
