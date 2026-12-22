package com.rajozost.anticheat.spigot;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Runs on Netty 4.0.23, the version the 1.8.8 server bundles. */
class ViaInputTapTest {

    private static final Logger LOG = Logger.getLogger("test");

    /** Stands for ViaVersion's decoder: records each frame it gets. */
    private static final class Recorder extends ChannelInboundHandlerAdapter {
        final List<Object> frames = new ArrayList<>();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            frames.add(msg);
        }
    }

    private static ByteBuf frame(int... bytes) {
        byte[] b = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            b[i] = (byte) bytes[i];
        }
        return Unpooled.wrappedBuffer(b);
    }

    @Test
    void readsOnlyTwoByteFramesWithTheInputId() {
        assertEquals(0x45, ViaInputTap.inputFlags(frame(0x2A, 0x45), 0x2A));
        assertEquals(0xFF, ViaInputTap.inputFlags(frame(0x2A, 0xFF), 0x2A));
        assertEquals(-1, ViaInputTap.inputFlags(frame(0x2A, 0x45), 0x2B));
        assertEquals(-1, ViaInputTap.inputFlags(frame(0x2A), 0x2A));
        assertEquals(-1, ViaInputTap.inputFlags(frame(0x2A, 0x01, 0x00), 0x2A));
        ByteBuf read = frame(0x00, 0x2A, 0x03);
        read.readByte();
        assertEquals(3, ViaInputTap.inputFlags(read, 0x2A));
        assertEquals(1, read.readerIndex());
    }

    @Test
    void sitsBeforeViaVersionAndPassesEveryFrameOnUnchanged() {
        Recorder via = new Recorder();
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelHandler[]{new ChannelInboundHandlerAdapter()});
        ch.pipeline().addFirst(ViaInputTap.VIA_DECODER, via);
        List<Integer> keys = new ArrayList<>();
        ViaInputTap tap = ViaInputTap.add(ch, 0x2A, (nanos, flags) -> keys.add(flags), LOG, "t");
        assertNotNull(tap);
        assertNull(ViaInputTap.add(ch, 0x2A, (nanos, flags) -> keys.add(flags), LOG, "t"), "one tap per pipeline");
        List<String> names = ch.pipeline().names();
        assertEquals(names.indexOf(ViaInputTap.VIA_DECODER) - 1, names.indexOf(ViaInputTap.NAME));

        ByteBuf move = frame(0x1D, 0, 0, 0, 0);
        ByteBuf input = frame(0x2A, 0x41);
        ByteBuf other = frame(0x2A, 0x41, 0x00);
        Object notABuffer = "message";
        ch.writeInbound(move, input, other, notABuffer);

        assertEquals(java.util.Arrays.asList(0x41), keys);
        assertEquals(4, via.frames.size());
        assertSame(move, via.frames.get(0));
        assertSame(input, via.frames.get(1));
        assertSame(other, via.frames.get(2));
        assertSame(notABuffer, via.frames.get(3));
        assertEquals(0, input.readerIndex());
        assertEquals(1, input.refCnt());

        // The plugin disables: the tap stops reading and leaves the pipeline.
        ViaInputTap.remove(ch, tap);
        assertEquals(-1, ch.pipeline().names().indexOf(ViaInputTap.NAME));
        ch.writeInbound(frame(0x2A, 0x01));
        assertEquals(1, keys.size());
        assertEquals(5, via.frames.size());
        ch.finish();
    }

    @Test
    void noViaVersionDecoderNoTap() {
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelHandler[]{new ChannelInboundHandlerAdapter()});
        assertNull(ViaInputTap.add(ch, 0x2A, (nanos, flags) -> { }, LOG, "t"));
        ch.finish();
    }

    @Test
    void aFailingSessionNeverStopsTheFrame() {
        Recorder via = new Recorder();
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelHandler[]{new ChannelInboundHandlerAdapter()});
        ch.pipeline().addFirst(ViaInputTap.VIA_DECODER, via);
        Logger quiet = Logger.getLogger("test.quiet");
        quiet.setUseParentHandlers(false);
        ViaInputTap.add(ch, 0x28, (nanos, flags) -> {
            throw new IllegalStateException("boom");
        }, quiet, "t");
        ByteBuf input = frame(0x28, 0x01);
        ch.writeInbound(input);
        assertEquals(1, via.frames.size());
        assertSame(input, via.frames.get(0));
        ch.finish();
    }
}
