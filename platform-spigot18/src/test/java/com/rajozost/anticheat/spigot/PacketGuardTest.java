package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

/** CrasherH's handler: which packets it counts as how large, and what comes after the one that closes the connection. */
class PacketGuardTest {

    private static final int LARGE = 200_000;

    private boolean closes = true;
    private int over;

    private final PacketGuard.Owner owner = new PacketGuard.Owner() {
        @Override
        public CheckSettings settings() {
            return CheckType.CRASHER_H.rule().settings;
        }

        @Override
        public boolean closes(int size, boolean report) {
            over++;
            return closes;
        }
    };

    private EmbeddedChannel channel() {
        EmbeddedChannel channel = new EmbeddedChannel(new PacketGuard.Handler(owner));
        channel.pipeline().addLast("decompress", new ChannelInboundHandlerAdapter());
        return channel;
    }

    /** A packet that says it unpacks to {@code size} bytes, and is ten itself. */
    private static ByteBuf packet(int size) {
        ByteBuf b = Unpooled.buffer();
        for (int v = size; ; v >>>= 7) {
            if ((v & ~0x7F) == 0) {
                return b.writeByte(v).writeZero(10);
            }
            b.writeByte(v & 0x7F | 0x80);
        }
    }

    @Test
    void sizeIsWhatThePacketUnpacksTo() {
        assertEquals(LARGE, PacketGuard.unpackedSize(packet(LARGE), true));
        assertEquals(11, PacketGuard.unpackedSize(packet(0), true));
        assertEquals(13, PacketGuard.unpackedSize(packet(LARGE), false));
        ByteBuf broken = Unpooled.wrappedBuffer(new byte[] {-1, -1, -1, -1, -1, -1});
        assertEquals(6, PacketGuard.unpackedSize(broken, true));
        ByteBuf negative = Unpooled.wrappedBuffer(new byte[] {-1, -1, -1, -1, 0x0F});
        assertEquals(5, PacketGuard.unpackedSize(negative, true));
        assertEquals(0, PacketGuard.unpackedSize(Unpooled.EMPTY_BUFFER, true));
    }

    @Test
    void closesAndLetsNothingMoreThrough() {
        EmbeddedChannel channel = channel();
        ByteBuf last = null;
        for (int i = 0; i < 30; i++) {
            last = packet(LARGE);
            channel.pipeline().fireChannelRead(last);
        }
        assertFalse(channel.isOpen());
        assertEquals(1, over);
        assertEquals(10, channel.inboundMessages().size()); // 2 MB of 200 KB each
        assertEquals(0, last.refCnt());
    }

    @Test
    void onlyReportsWhenItMayNotClose() {
        closes = false;
        EmbeddedChannel channel = channel();
        for (int i = 0; i < 30; i++) {
            channel.pipeline().fireChannelRead(packet(LARGE));
        }
        assertTrue(channel.isOpen());
        assertEquals(30, channel.inboundMessages().size());
        assertEquals(20, over);
    }
}
