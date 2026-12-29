package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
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
 * Reads a 1.21.2+ client's {@code PLAYER_INPUT} (its keys) and {@code CLIENT_TICK_END} before ViaVersion on this server
 * cancels them for a server before 1.21.2 ({@code ConnectionEvents.clientInput}, {@code clientTickDone}), and an older
 * client's sneak on a 1.21.6+ server, which ViaBackwards tells it with the keys it makes up, on a timer. One per such
 * connection, right in front of ViaVersion's decoder, where each frame is one packet of the client's own protocol,
 * decompressed (ViaVersion moves its decoder behind the decompressor when compression starts, during the login, before
 * the session exists). Each frame is passed on unchanged; the handler looks at a few bytes of it: no copy, no
 * allocation.
 * It runs on the connection's event loop before ViaVersion and PacketEvents handle the same frame, so the keys reach the
 * session in wire order; the end of a tick is told once they have handled it, after the flying packet ViaVersion 5.13+
 * may make of it.
 */
final class ViaInputTap extends ChannelInboundHandlerAdapter {

    static final String NAME = "cryon-input";
    /** ViaVersion's decoder ({@code ViaInjector.getDecoderName}). */
    static final String VIA_DECODER = "via-decoder";

    /** Receives what the tap reads ({@link ClientTicks}). */
    interface Reader {
        /** The key byte of a {@code PLAYER_INPUT}. */
        void clientInput(long nanos, int flags);

        /** A {@code PLAYER_COMMAND} that starts or stops a sneak. */
        void clientSneak(long nanos, boolean sneaks);

        /** A {@code CLIENT_TICK_END}, once ViaVersion and the checks have handled its frame. */
        void clientTickDone(long nanos);
    }

    private final Reader reader;
    private final int inputId;
    private final int tickEndId;
    private final int sneakId;
    private final Logger log;
    private final String name;
    /** False once the plugin disables: the handler then only passes frames on until it is removed. */
    private volatile boolean active = true;
    private boolean failed;

    private ViaInputTap(Reader reader, int protocol, Logger log, String name) {
        this.reader = reader;
        this.inputId = Protocols.playerInputPacketId(protocol);
        this.tickEndId = Protocols.tickEndPacketId(protocol);
        this.sneakId = Protocols.sneakPacketId(protocol);
        this.log = log;
        this.name = name;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        boolean tickEnd = false;
        if (active && msg instanceof ByteBuf && sneakId >= 0) {
            sneak((ByteBuf) msg);
        } else if (active && msg instanceof ByteBuf) {
            ByteBuf frame = (ByteBuf) msg;
            tickEnd = isTickEnd(frame, tickEndId);
            int flags = tickEnd ? -1 : inputFlags(frame, inputId);
            if (flags >= 0) {
                try {
                    reader.clientInput(System.nanoTime(), flags);
                } catch (RuntimeException e) {
                    failed("keys", e);
                }
            }
        }
        ctx.fireChannelRead(msg);
        if (tickEnd) {
            try {
                reader.clientTickDone(System.nanoTime());
            } catch (RuntimeException e) {
                failed("tick end", e);
            }
        }
    }

    private void sneak(ByteBuf frame) {
        int action = playerCommand(frame, sneakId);
        if (action != ConnectionEvents.ACTION_START_SNEAKING && action != ConnectionEvents.ACTION_STOP_SNEAKING) {
            return;
        }
        try {
            reader.clientSneak(System.nanoTime(), action == ConnectionEvents.ACTION_START_SNEAKING);
        } catch (RuntimeException e) {
            failed("sneak", e);
        }
    }

    private void failed(String what, RuntimeException e) {
        if (!failed) {
            failed = true;
            log.log(Level.WARNING, "Reading the " + what + " of " + name + " failed", e);
        }
    }

    /** Whether {@code frame} is a {@code CLIENT_TICK_END} packet: its id {@code packetId} alone, one byte. */
    static boolean isTickEnd(ByteBuf frame, int packetId) {
        int at = frame.readerIndex();
        return frame.writerIndex() - at == 1 && frame.getByte(at) == packetId;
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
     * The action of {@code frame} if it is a {@code PLAYER_COMMAND} packet with id {@code packetId}: the player's entity
     * id, the action and a number, all varints; otherwise -1. Reads without moving the reader index.
     */
    static int playerCommand(ByteBuf frame, int packetId) {
        int at = frame.readerIndex();
        int end = frame.writerIndex();
        if (end - at < 4 || frame.getByte(at) != packetId) {
            return -1;
        }
        do {
            at++;
        } while (at < end && frame.getByte(at) < 0);
        return at + 1 < end ? frame.getByte(at + 1) : -1;
    }

    /** Whether the server is told less than the client says: its keys and tick ends, or when it sneaks. */
    static boolean wanted(int client, int server) {
        return Protocols.sendsTickEnd(server) ? server >= Protocols.V1_21_6 && Protocols.sneakPacketId(client) >= 0
                : Protocols.playerInputPacketId(client) >= 0;
    }

    /**
     * Puts a tap in front of ViaVersion's decoder for a client that ViaVersion on this server translates and that is
     * {@link #wanted} (none behind a proxy-side ViaVersion: the server sees its own protocol then). On the connection's
     * event loop; from then on the session's context reports the keys, none held until the first packet (a new client
     * starts with none and sends them when they change).
     */
    static void install(Session session, Logger log) {
        boolean keys = Protocols.playerInputPacketId(session.protocol()) >= 0;
        Object channel = session.user().getChannel();
        if (!wanted(session.protocol(), session.engine().protocol()) || !(channel instanceof Channel)) {
            return;
        }
        Channel ch = (Channel) channel;
        String name = session.context().name();
        try {
            ch.eventLoop().execute(() -> {
                ViaInputTap tap = add(ch, session.protocol(), session.clientTicks, log, name);
                if (tap != null) {
                    session.inputTap = tap;
                    if (keys) {
                        session.sink().clientInput(System.nanoTime(), InputKeys.STATE);
                    }
                }
            });
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops).
        }
    }

    /**
     * Event loop: adds a tap reading the packets of a client of {@code protocol} in front of ViaVersion's decoder, or
     * returns null when the pipeline has no such decoder, already has a tap or the connection closed.
     */
    static ViaInputTap add(Channel ch, int protocol, Reader reader, Logger log, String name) {
        ChannelPipeline pipeline = ch.pipeline();
        if (!ch.isOpen() || pipeline.get(VIA_DECODER) == null || pipeline.get(NAME) != null) {
            return null;
        }
        ViaInputTap tap = new ViaInputTap(reader, protocol, log, name);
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
