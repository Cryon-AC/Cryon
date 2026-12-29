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
 * Reads what a client says and ViaVersion or ViaBackwards on this server keeps from it or tells it later:
 * <ul>
 * <li>a 1.21.2+ client's {@code PLAYER_INPUT} (its keys) and {@code CLIENT_TICK_END}, cancelled for a server before 1.21.2
 * ({@code ConnectionEvents.clientInput}, {@code clientTickDone});
 * <li>an older client's sneak on a 1.21.6+ server, told with the keys that ViaBackwards makes up, on a timer;
 * <li>a 1.21.2/1.21.3 client's {@code ACCEPT_TELEPORTATION} and {@code MOVE_PLAYER_POS_ROT} on a 26.3+ server
 * ({@link Protocols#answersApart}): ViaBackwards takes the position out of one of them and puts it into the other.
 * </ul>
 * One per such connection, right in front of ViaVersion's decoder, where each frame is one packet of the client's own
 * protocol, decompressed (ViaVersion moves its decoder behind the decompressor when compression starts, during the
 * login, before the session exists). Each frame is passed on unchanged; the handler looks at a few bytes of it: no copy,
 * no allocation.
 * It runs on the connection's event loop before ViaVersion and PacketEvents handle the same frame, so the keys reach the
 * session in wire order; the end of a tick is told once they have handled it, after the flying packet ViaVersion 5.13+
 * may make of it.
 */
final class ViaInputTap extends ChannelInboundHandlerAdapter {

    static final String NAME = "cryon-input";
    /** ViaVersion's decoder ({@code ViaInjector.getDecoderName}). */
    static final String VIA_DECODER = "via-decoder";

    /** 1.21.2 and 1.21.3: {@code ACCEPT_TELEPORTATION}. */
    private static final int ACCEPT_ID = 0x00;

    /** Receives what the tap reads ({@link ClientTicks}). */
    interface Reader {
        /** The key byte of a {@code PLAYER_INPUT}. */
        void clientInput(long nanos, int flags);

        /** A {@code PLAYER_COMMAND} that starts or stops a sneak. */
        void clientSneak(long nanos, boolean sneaks);

        /** An {@code ACCEPT_TELEPORTATION}. */
        void clientAccepted(long nanos, int teleport);

        /** A {@code CLIENT_TICK_END}, once ViaVersion and the checks have handled its frame. */
        void clientTickDone(long nanos);
    }

    private final Reader reader;
    private final int inputId;
    private final int tickEndId;
    private final int sneakId;
    private final boolean answersApart;
    private final Logger log;
    private final String name;
    /** False once the plugin disables: the handler then only passes frames on until it is removed. */
    private volatile boolean active = true;
    private boolean failed;
    /** Where {@link #answersApart}: the client's move in the frame that is passed on now. */
    private final OwnMove move = new OwnMove();
    private boolean moves;

    private ViaInputTap(Reader reader, int protocol, int server, Logger log, String name) {
        this.reader = reader;
        this.inputId = Protocols.playerInputPacketId(protocol);
        this.tickEndId = Protocols.tickEndPacketId(protocol);
        this.sneakId = Protocols.sneakPacketId(protocol);
        this.answersApart = Protocols.answersApart(protocol, server);
        this.log = log;
        this.name = name;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        boolean tickEnd = false;
        if (active && msg instanceof ByteBuf && answersApart) {
            answer((ByteBuf) msg);
        } else if (active && msg instanceof ByteBuf && sneakId >= 0) {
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
        moves = false;
        if (tickEnd) {
            try {
                reader.clientTickDone(System.nanoTime());
            } catch (RuntimeException e) {
                failed("tick end", e);
            }
        }
    }

    private void answer(ByteBuf frame) {
        int at = frame.readerIndex();
        int length = frame.writerIndex() - at;
        moves = move.read(frame);
        if (length > 1 && length <= 6 && frame.getByte(at) == ACCEPT_ID) {
            try {
                reader.clientAccepted(System.nanoTime(), varInt(frame, at + 1));
            } catch (RuntimeException e) {
                failed("teleport's answer", e);
            }
        }
    }

    private static int varInt(ByteBuf frame, int from) {
        int value = 0;
        int at = from;
        for (int shift = 0; at < frame.writerIndex(); shift += 7) {
            int b = frame.getByte(at++);
            value |= (b & 0x7F) << shift;
            if (b >= 0) {
                break;
            }
        }
        return value;
    }

    /**
     * While a frame of a client that {@link Protocols#answersApart} is handled: what it says if it is a {@code
     * MOVE_PLAYER_POS_ROT}, otherwise null.
     */
    OwnMove move() {
        return moves ? move : null;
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

    /** Whether the server is told less than the client says: its keys and tick ends, when it sneaks or which answer. */
    static boolean wanted(int client, int server) {
        return moves(client, server)
                || !Protocols.sendsTickEnd(server) && Protocols.playerInputPacketId(client) >= 0;
    }

    /** Of that what moves the player: when it sneaks, and which position answers a teleport. */
    static boolean moves(int client, int server) {
        return Protocols.sendsTickEnd(server) && (Protocols.answersApart(client, server)
                || server >= Protocols.V1_21_6 && Protocols.sneakPacketId(client) >= 0);
    }

    /** Its own part of {@link ViaTaps#install}. */
    static void add(Session session, Channel ch, Logger log) {
        int server = session.engine().protocol();
        ViaInputTap tap = add(ch, session.protocol(), server, session.clientTicks, log, session.context().name());
        if (tap != null) {
            session.inputTap = tap;
            if (!Protocols.sendsTickEnd(server) && Protocols.playerInputPacketId(session.protocol()) >= 0) {
                // None held until the first packet: a new client starts with none and sends them when they change.
                session.sink().clientInput(System.nanoTime(), InputKeys.STATE);
            }
        }
    }

    /**
     * Event loop: adds a tap reading the packets of a client of {@code protocol} to a server of {@code server} in front of
     * ViaVersion's decoder, or returns null when the pipeline has no such decoder, already has a tap or the connection
     * closed.
     */
    static ViaInputTap add(Channel ch, int protocol, int server, Reader reader, Logger log, String name) {
        ViaInputTap tap = new ViaInputTap(reader, protocol, server, log, name);
        return ViaTaps.add(ch, VIA_DECODER, NAME, tap) ? tap : null;
    }

    /** From now on it only passes frames on. */
    void stop() {
        active = false;
    }
}
