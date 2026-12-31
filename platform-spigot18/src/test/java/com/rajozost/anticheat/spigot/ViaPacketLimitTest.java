package com.rajozost.anticheat.spigot;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What ViaVersion counts of a client that answers our pings. */
class ViaPacketLimitTest {

    private static final int PONG = 0x2C;
    private static final int KEEP_ALIVE = 0x1B;

    /** ViaVersion's {@code PacketTracker}, as far as its switch goes. */
    public static class Tracker {
        private boolean enabled = true;

        public boolean isPacketLimiterEnabled() {
            return enabled;
        }

        public void setPacketLimiterEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    private final Tracker tracker = new Tracker();
    private int counted;
    private int read;
    private int asked;

    private EmbeddedChannel client(ViaLimiter limiter) {
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelHandler[]{new ChannelInboundHandlerAdapter()});
        ch.pipeline().addFirst(ViaInputTap.VIA_DECODER, new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                read++;
                if (tracker.isPacketLimiterEnabled()) {
                    counted++;
                }
            }
        });
        assertTrue(ViaTaps.add(ch, ViaInputTap.VIA_DECODER, ViaPacketLimit.NAME,
                new ViaPacketLimit(() -> asked, () -> limiter)));
        return ch;
    }

    private static ByteBuf pong(int id) {
        return Unpooled.buffer().writeByte(PONG).writeInt(id);
    }

    /** What ViaVersion asks a 1.17+ client for a transaction of a 1.8 server. */
    private static int transaction(int window, int number) {
        return 1 << 30 | window << 16 | number & 0xFFFF;
    }

    private static ByteBuf keepAlive(long id) {
        return Unpooled.buffer().writeByte(KEEP_ALIVE).writeLong(id);
    }

    @Test
    void ourOwnAnswersAreNotCounted() throws ReflectiveOperationException {
        EmbeddedChannel ch = client(new ViaLimiter(tracker));
        asked = 4;
        ch.writeInbound(pong(transaction(0, -1)), pong(transaction(0, -32767)), pong(-7),
                keepAlive(-1_000_000_003L));
        assertEquals(4, read);
        assertEquals(0, counted);
        assertTrue(tracker.isPacketLimiterEnabled(), "on again after each");
        ch.finish();
    }

    @Test
    void everythingElseIs() throws ReflectiveOperationException {
        EmbeddedChannel ch = client(new ViaLimiter(tracker));
        asked = 100;
        ch.writeInbound(pong(transaction(0, 5)), pong(transaction(3, -5)), pong(12), pong(-40_000), keepAlive(1234567L),
                Unpooled.buffer().writeByte(0x0C), Unpooled.buffer().writeByte(PONG).writeZero(5), "no buffer");
        assertEquals(8, read);
        assertEquals(8, counted);
        ch.finish();
    }

    @Test
    void moreAnswersThanWeAskedForAreCounted() throws ReflectiveOperationException {
        EmbeddedChannel ch = client(new ViaLimiter(tracker));
        asked = 10;
        for (int i = 0; i < 500; i++) {
            ch.writeInbound(pong(transaction(0, -1)));
        }
        assertEquals(500, read);
        assertEquals(490, counted);
        ch.finish();
    }

    @Test
    void aLimitTheOwnerSwitchedOffStaysOff() throws ReflectiveOperationException {
        tracker.setPacketLimiterEnabled(false);
        EmbeddedChannel ch = client(new ViaLimiter(tracker));
        asked = 1;
        ch.writeInbound(pong(-7));
        assertEquals(1, read);
        assertFalse(tracker.isPacketLimiterEnabled());
        ch.finish();
    }

    @Test
    void withoutViaVersionsSwitchTheFramesStillPass() {
        EmbeddedChannel ch = client(null);
        asked = 1;
        ch.writeInbound(pong(-7));
        assertEquals(1, read);
        assertEquals(1, counted);
        ch.finish();
    }
}
