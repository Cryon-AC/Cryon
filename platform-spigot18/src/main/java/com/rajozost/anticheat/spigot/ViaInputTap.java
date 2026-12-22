package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reads a 1.21.2+ client's {@code PLAYER_INPUT} (its keys) before ViaVersion on this server cancels it for the 1.8
 * server ({@code ConnectionEvents.clientInput}). One per such connection, right in front of ViaVersion's decoder, where
 * each frame is one packet of the client's own protocol, decompressed (ViaVersion moves its decoder behind the
 * decompressor when compression starts, during the login, before the session exists). Each frame is passed on
 * unchanged; the handler looks at two bytes of it: no copy, no allocation. It runs on the connection's event loop
 * before ViaVersion and PacketEvents handle the same frame, so the keys reach the session in wire order.
 */
final class ViaInputTap extends ChannelInboundHandlerAdapter {

    static final String NAME = "cryon-input";
    /** ViaVersion's decoder ({@code ViaInjector.getDecoderName}). */
    static final String VIA_DECODER = "via-decoder";

    /** Receives the key byte of each {@code PLAYER_INPUT} ({@link Session#clientInput}). */
    interface Keys {
        void clientInput(long nanos, int flags);
    }

    private final Keys keys;
    private final int packetId;
    private final Logger log;
    private final String name;
    /** False once the plugin disables: the handler then only passes frames on until it is removed. */
    private volatile boolean active = true;
    private boolean failed;

    private ViaInputTap(Keys keys, int packetId, Logger log, String name) {
        this.keys = keys;
        this.packetId = packetId;
        this.log = log;
        this.name = name;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (active && msg instanceof ByteBuf) {
            int flags = inputFlags((ByteBuf) msg, packetId);
            if (flags >= 0) {
                try {
                    keys.clientInput(System.nanoTime(), flags);
                } catch (RuntimeException e) {
                    if (!failed) {
                        failed = true;
                        log.log(Level.WARNING, "Reading the keys of " + name + " failed", e);
                    }
                }
            }
        }
        ctx.fireChannelRead(msg);
    }

    /**
     * The key byte of {@code frame} if it is a {@code PLAYER_INPUT} packet with id {@code packetId} (one varint byte for
     * every id it has, then the keys: two bytes in all), otherwise -1. Reads without moving the reader index.
     */
    static int inputFlags(ByteBuf frame, int packetId) {
        int at = frame.readerIndex();
        if (frame.writerIndex() - at != 2 || frame.getByte(at) != packetId) {
            return -1;
        }
        return frame.getByte(at + 1) & 0xFF;
    }

    /**
     * Puts a tap in front of ViaVersion's decoder for a 1.21.2+ client that ViaVersion on this server translates
     * (none behind a proxy-side ViaVersion: the server sees protocol 47 then). On the connection's event loop; from
     * then on the session's context reports the keys, none held until the first packet (a new client starts with
     * none and sends them when they change).
     */
    static void install(Session session, Logger log) {
        int id = Protocols.playerInputPacketId(session.protocol());
        Object channel = session.user().getChannel();
        if (id < 0 || !(channel instanceof Channel)) {
            return;
        }
        Channel ch = (Channel) channel;
        Keys keys = session::clientInput;
        String name = session.context().name();
        try {
            ch.eventLoop().execute(() -> {
                ViaInputTap tap = add(ch, id, keys, log, name);
                if (tap != null) {
                    session.inputTap = tap;
                    session.sink().clientInput(System.nanoTime(), InputKeys.STATE);
                }
            });
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops).
        }
    }

    /**
     * Event loop: adds a tap reading {@code packetId} in front of ViaVersion's decoder, or returns null when the
     * pipeline has no such decoder, already has a tap or the connection closed.
     */
    static ViaInputTap add(Channel ch, int packetId, Keys keys, Logger log, String name) {
        ChannelPipeline pipeline = ch.pipeline();
        if (!ch.isOpen() || pipeline.get(VIA_DECODER) == null || pipeline.get(NAME) != null) {
            return null;
        }
        ViaInputTap tap = new ViaInputTap(keys, packetId, log, name);
        try {
            pipeline.addBefore(VIA_DECODER, NAME, tap);
        } catch (RuntimeException e) {
            // The decoder went away (the connection closed) between the check and the add.
            return null;
        }
        return tap;
    }

    /** Takes the session's tap out of its pipeline (the plugin disables); it only passes frames on until then. */
    static void remove(Session session) {
        ViaInputTap tap = session.inputTap;
        Object channel = session.user().getChannel();
        if (tap == null || !(channel instanceof Channel)) {
            return;
        }
        session.inputTap = null;
        tap.active = false;
        Channel ch = (Channel) channel;
        try {
            ch.eventLoop().execute(() -> remove(ch, tap));
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops): the connection goes with it.
        }
    }

    /** Event loop: removes {@code tap} if it is still in the pipeline. */
    static void remove(Channel ch, ViaInputTap tap) {
        tap.active = false;
        ChannelPipeline pipeline = ch.pipeline();
        ChannelHandler current = pipeline.get(NAME);
        if (current == tap) {
            try {
                pipeline.remove(tap);
            } catch (RuntimeException ignored) {
                // Already gone with the connection.
            }
        }
    }
}
