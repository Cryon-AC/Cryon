package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs on Netty 4.0.23, the version the 1.8.8 server bundles. */
class ViaInputTapTest {

    private static final Logger LOG = Logger.getLogger("test");

    /** Stands for ViaVersion's decoder: records each frame it gets. */
    private static final class Recorder extends ChannelInboundHandlerAdapter {
        final List<Object> frames = new ArrayList<>();
        Runnable onRead = () -> { };

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            frames.add(msg);
            onRead.run();
        }
    }

    private static final class Reads implements ViaInputTap.Reader {
        final List<Integer> keys = new ArrayList<>();
        final List<Boolean> sneaks = new ArrayList<>();
        /** Each teleport, and the frames ViaVersion had when its answer was told. */
        final List<Integer> accepted = new ArrayList<>();
        /** The frames ViaVersion had when each tick end was told. */
        final List<Integer> tickEnds = new ArrayList<>();
        final Recorder via;

        Reads(Recorder via) {
            this.via = via;
        }

        @Override
        public void clientInput(long nanos, int flags) {
            keys.add(flags);
        }

        @Override
        public void clientSneak(long nanos, boolean sneaks) {
            this.sneaks.add(sneaks);
        }

        @Override
        public void clientAccepted(long nanos, int teleport) {
            accepted.add(teleport);
            accepted.add(via.frames.size());
        }

        @Override
        public void clientTickDone(long nanos) {
            tickEnds.add(via.frames.size());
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
        Reads reads = new Reads(via);
        ViaInputTap tap = ViaInputTap.add(ch, Protocols.V1_21_6, 47, reads, LOG, "t");
        assertNotNull(tap);
        assertNull(ViaInputTap.add(ch, Protocols.V1_21_6, 47, reads, LOG, "t"), "one tap per pipeline");
        List<String> names = ch.pipeline().names();
        assertEquals(names.indexOf(ViaInputTap.VIA_DECODER) - 1, names.indexOf(ViaInputTap.NAME));

        ByteBuf move = frame(0x1D, 0, 0, 0, 0);
        ByteBuf input = frame(0x2A, 0x41);
        ByteBuf other = frame(0x2A, 0x41, 0x00);
        Object notABuffer = "message";
        ch.writeInbound(move, input, other, notABuffer);

        assertEquals(Arrays.asList(0x41), reads.keys);
        assertEquals(4, via.frames.size());
        assertSame(move, via.frames.get(0));
        assertSame(input, via.frames.get(1));
        assertSame(other, via.frames.get(2));
        assertSame(notABuffer, via.frames.get(3));
        assertEquals(0, input.readerIndex());
        assertEquals(1, input.refCnt());

        // The end of a tick is told once ViaVersion has its frame: what it makes of that comes first.
        ch.writeInbound(frame(0x0C), frame(0x0B), frame(0x0C, 0x00), frame(0x0C));
        assertEquals(Arrays.asList(5, 8), reads.tickEnds);
        assertEquals(1, reads.keys.size());

        // The plugin disables: the tap stops reading and leaves the pipeline.
        tap.stop();
        ViaTaps.remove(ch, ViaInputTap.NAME, tap);
        assertEquals(-1, ch.pipeline().names().indexOf(ViaInputTap.NAME));
        ch.writeInbound(frame(0x2A, 0x01), frame(0x0C));
        assertEquals(1, reads.keys.size());
        assertEquals(2, reads.tickEnds.size());
        assertEquals(10, via.frames.size());
        ch.finish();
    }

    @Test
    void noViaVersionDecoderNoTap() {
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelHandler[]{new ChannelInboundHandlerAdapter()});
        assertNull(ViaInputTap.add(ch, Protocols.V1_21_6, 47, new Reads(new Recorder()), LOG, "t"));
        ch.finish();
    }

    @Test
    void aFailingSessionNeverStopsTheFrame() {
        Recorder via = new Recorder();
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelHandler[]{new ChannelInboundHandlerAdapter()});
        ch.pipeline().addFirst(ViaInputTap.VIA_DECODER, via);
        Logger quiet = Logger.getLogger("test.quiet");
        quiet.setUseParentHandlers(false);
        ViaInputTap.add(ch, Protocols.V1_21_2, 47, new ViaInputTap.Reader() {
            @Override
            public void clientInput(long nanos, int flags) {
                throw new IllegalStateException("boom");
            }

            @Override
            public void clientSneak(long nanos, boolean sneaks) {
                throw new IllegalStateException("boom");
            }

            @Override
            public void clientAccepted(long nanos, int teleport) {
                throw new IllegalStateException("boom");
            }

            @Override
            public void clientTickDone(long nanos) {
                throw new IllegalStateException("boom");
            }
        }, quiet, "t");
        ByteBuf input = frame(0x28, 0x01);
        ByteBuf tickEnd = frame(0x0B);
        ch.writeInbound(input, tickEnd);
        assertEquals(2, via.frames.size());
        assertSame(input, via.frames.get(0));
        assertSame(tickEnd, via.frames.get(1));
        ch.finish();
    }

    @Test
    void anOlderClientsSneakOnAServerThatIsToldLate() {
        Recorder via = new Recorder();
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelHandler[]{new ChannelInboundHandlerAdapter()});
        ch.pipeline().addFirst(ViaInputTap.VIA_DECODER, via);
        Reads reads = new Reads(via);
        ViaInputTap.add(ch, Protocols.V1_21, Protocols.V1_21_6, reads, LOG, "t");
        // The player's entity id 300, the action and a number.
        ch.writeInbound(frame(0x25, 0xAC, 0x02, 0x00, 0x00), frame(0x25, 0xAC, 0x02, 0x03, 0x00),
                frame(0x25, 0x07, 0x01, 0x00), frame(0x24, 0x07, 0x00, 0x00), frame(0x25), frame(0x25, 0xAC, 0x82, 0x80), frame(0x0B));
        assertEquals(Arrays.asList(true, false), reads.sneaks);
        assertEquals(7, via.frames.size());
        assertEquals(0, reads.keys.size() + reads.tickEnds.size());
        ch.finish();
    }

    @Test
    void theTeleportAnswerThatViaBackwardsKeeps() {
        Recorder via = new Recorder();
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelHandler[]{new ChannelInboundHandlerAdapter()});
        ch.pipeline().addFirst(ViaInputTap.VIA_DECODER, via);
        Reads reads = new Reads(via);
        ViaInputTap tap = ViaInputTap.add(ch, Protocols.V1_21_2, Protocols.V26_3, reads, LOG, "t");
        List<String> moves = new ArrayList<>();
        via.onRead = () -> moves.add(tap.move() == null ? "-" : tap.move().x + " " + tap.move().y + " " + tap.move().z
                + " " + tap.move().yaw + " " + tap.move().pitch + " " + tap.move().onGround);
        ByteBuf move = Unpooled.buffer().writeByte(0x1D).writeDouble(1.5).writeDouble(64.0).writeDouble(-3.25)
                .writeFloat(90.0F).writeFloat(-12.5F);
        ch.writeInbound(move.copy().writeByte(1), move.copy().writeByte(2), frame(0x00, 0xAC, 0x02), frame(0x00, 0x05),
                frame(0x01, 0x05), frame(0x28, 0x01), frame(0x0B));
        assertEquals(Arrays.asList("1.5 64.0 -3.25 90.0 -12.5 true", "1.5 64.0 -3.25 90.0 -12.5 false", "-", "-", "-", "-",
                "-"), moves, "the second flag: only against a wall");
        assertNull(tap.move(), "only while its frame is handled");
        assertEquals(Arrays.asList(300, 2, 5, 3), reads.accepted);
        assertEquals(7, via.frames.size());
        assertEquals(0, reads.keys.size() + reads.tickEnds.size(), "the server has the packets of both");
        ch.finish();
    }

    @Test
    void onlyWhereTheServerIsToldLess() {
        assertTrue(ViaInputTap.wanted(Protocols.V1_21_2, 47));
        assertTrue(ViaInputTap.wanted(Protocols.V1_21_11, Protocols.V1_21));
        assertTrue(ViaInputTap.wanted(Protocols.V1_21, Protocols.V1_21_6));
        assertTrue(ViaInputTap.wanted(Protocols.V1_20, Protocols.V1_21_6));
        assertFalse(ViaInputTap.wanted(Protocols.V1_20_3, Protocols.V1_21_5));
        assertFalse(ViaInputTap.wanted(Protocols.V1_21, 47));
        assertFalse(ViaInputTap.wanted(Protocols.V1_21, Protocols.V1_21_5));
        assertFalse(ViaInputTap.wanted(Protocols.V1_21_5, Protocols.V1_21_6));
        assertFalse(ViaInputTap.wanted(Protocols.V26_4, Protocols.V1_21_11));
        assertTrue(ViaInputTap.wanted(Protocols.V1_21_2, Protocols.V26_3));
        assertFalse(ViaInputTap.wanted(Protocols.V1_21_2, Protocols.V26_2));
        assertFalse(ViaInputTap.wanted(Protocols.V1_21_4, Protocols.V26_3));
    }
}
