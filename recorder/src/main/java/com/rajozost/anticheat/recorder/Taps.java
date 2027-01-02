package com.rajozost.anticheat.recorder;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;

/**
 * Two listeners in a connection's pipeline. They stand closer to the client than every other plugin's (only the
 * compression and ViaVersion's translation are nearer), so they see what a client really sent, before another anticheat
 * takes a packet out, and what it really gets. Each packet is passed on as the same object, unchanged, whatever happens
 * here; neither listener ever writes one of its own.
 */
final class Taps {

    private static final String IN = "cryon-recorder-in";
    private static final String OUT = "cryon-recorder-out";
    private static final String VIA_IN = "via-decoder";
    private static final String VIA_OUT = "via-encoder";

    private Taps() {
    }

    /** The player's Netty channel, read from the server's own fields. */
    static Channel channel(Player player) throws ReflectiveOperationException {
        Object handle = player.getClass().getMethod("getHandle").invoke(player);
        Object connection = field(handle, "playerConnection");
        Object network = field(connection, "networkManager");
        return (Channel) field(network, "channel");
    }

    private static Object field(Object of, String name) throws ReflectiveOperationException {
        Field f = of.getClass().getField(name);
        return f.get(of);
    }

    /** Event loop. False if the connection is closed or its pipeline is not one of a 1.8.8 server. */
    static boolean install(Connection c) {
        ChannelPipeline pipeline = c.channel.pipeline();
        String in = first(pipeline, VIA_IN, "decompress", "splitter");
        String out = first(pipeline, VIA_OUT, "compress", "prepender");
        if (!c.channel.isOpen() || in == null || out == null || pipeline.get(IN) != null) {
            return false;
        }
        pipeline.addAfter(in, IN, new In(c));
        pipeline.addAfter(out, OUT, new Out(c));
        return true;
    }

    /** Event loop. */
    static void remove(Connection c) {
        ChannelPipeline pipeline = c.channel.pipeline();
        for (String name : new String[] {IN, OUT}) {
            ChannelHandler tap = pipeline.get(name);
            if (tap != null) {
                pipeline.remove(tap);
            }
        }
    }

    private static String first(ChannelPipeline pipeline, String... names) {
        for (String name : names) {
            if (pipeline.get(name) != null) {
                return name;
            }
        }
        return null;
    }

    private static final class In extends ChannelInboundHandlerAdapter {

        private final Connection connection;

        In(Connection connection) {
            this.connection = connection;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof ByteBuf) {
                connection.client((ByteBuf) msg);
            }
            ctx.fireChannelRead(msg);
        }
    }

    private static final class Out extends ChannelOutboundHandlerAdapter {

        private final Connection connection;

        Out(Connection connection) {
            this.connection = connection;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (msg instanceof ByteBuf) {
                connection.server((ByteBuf) msg);
            }
            ctx.write(msg, promise);
        }
    }
}
