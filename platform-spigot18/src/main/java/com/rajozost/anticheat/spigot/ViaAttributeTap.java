package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.Property;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.PropertyModifier;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reads what a 1.21+ client on a 1.20.5/1.20.6 server is told of its own attributes. The server does not know those of
 * Efficiency, Soul Speed, Swift Sneak and Depth Strider: ViaVersion makes them of what the player wears and holds and
 * writes packets of its own ({@code EfficiencyAttributeStorage}), which no listener for the server's packets sees. This
 * handler is right behind ViaVersion's encoder, where each buffer is one packet in the client's own protocol, not yet
 * compressed, in the order of the connection. It compares the id of each and reads the client's own attributes only.
 * On the connection's event loop.
 */
final class ViaAttributeTap extends ChannelOutboundHandlerAdapter {

    static final String NAME = "cryon-attributes";
    /** ViaVersion's encoder ({@code ViaInjector.getEncoderName}). */
    static final String VIA_ENCODER = "via-encoder";

    /** Receives what the client is told of itself. */
    interface Reader {
        /** The client's own entity id. */
        int self();

        /** Its attributes in one packet, which is on its way behind everything told before. */
        void attributes(List<Property> told);
    }

    private final Reader reader;
    private final int packetId;
    private final ClientVersion version;
    private final Logger log;
    private final String name;
    /** False once the plugin disables: the handler then only passes packets on until it is removed. */
    private volatile boolean active = true;
    private boolean failed;

    ViaAttributeTap(Reader reader, int protocol, Logger log, String name) {
        this.reader = reader;
        this.packetId = Protocols.attributesPacketId(protocol);
        // PacketEvents 2.14.0 knows the attributes up to 26.3; 26.4 has the same.
        this.version = ClientVersion.getById(Math.min(protocol, Protocols.V26_3));
        this.log = log;
        this.name = name;
    }

    /** Whether ViaVersion makes the client's attributes. */
    static boolean wanted(int client, int server) {
        return server >= Protocols.V1_20_5 && server < Protocols.V1_21 && Protocols.attributesPacketId(client) >= 0;
    }

    /** Its own part of {@link ViaTaps#install}. */
    static void add(Session session, Channel ch, Logger log) {
        ViaAttributeTap tap = new ViaAttributeTap(new Reader() {
            @Override
            public int self() {
                return session.context().selfEntityId();
            }

            @Override
            public void attributes(List<Property> told) {
                ModernOwnPlayer.attributes(session, told);
            }
        }, session.protocol(), log, session.context().name());
        if (ViaTaps.add(ch, VIA_ENCODER, NAME, tap)) {
            session.attributeTap = tap;
        }
    }

    /** From now on it only passes packets on. */
    void stop() {
        active = false;
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        List<Property> told = null;
        if (active && msg instanceof ByteBuf && id((ByteBuf) msg) == packetId) {
            try {
                told = read((ByteBuf) msg);
            } catch (RuntimeException e) {
                failed(e);
            }
        }
        ctx.write(msg, promise);
        if (told != null) {
            try {
                reader.attributes(told);
            } catch (RuntimeException e) {
                failed(e);
            }
        }
    }

    private void failed(RuntimeException e) {
        if (!failed) {
            failed = true;
            log.log(Level.WARNING, "Reading the attributes of " + name + " failed", e);
        }
    }

    /** The packet id a buffer starts with, up to two bytes as every id has, or -1. Leaves the reader index. */
    static int id(ByteBuf packet) {
        int at = packet.readerIndex();
        int length = packet.writerIndex() - at;
        if (length < 2) {
            return -1;
        }
        int low = packet.getByte(at);
        return low >= 0 ? low : low & 0x7F | packet.getByte(at + 1) << 7;
    }

    /** The client's own attributes in the packet, or null if it is about another entity. Leaves the reader index. */
    private List<Property> read(ByteBuf packet) {
        ByteBuf in = packet.duplicate();
        varInt(in); // the packet's id
        if (varInt(in) != reader.self()) {
            return null;
        }
        List<Property> told = new ArrayList<>();
        for (int left = varInt(in); left > 0; left--) {
            Attribute attribute = Attributes.getById(version, varInt(in));
            double base = in.readDouble();
            List<PropertyModifier> modifiers = new ArrayList<>();
            for (int more = varInt(in); more > 0; more--) {
                byte[] key = new byte[Math.min(varInt(in), in.readableBytes())];
                in.readBytes(key);
                double amount = in.readDouble();
                modifiers.add(new PropertyModifier(new ResourceLocation(new String(key, StandardCharsets.UTF_8)), amount,
                        PropertyModifier.Operation.VALUES[varInt(in)]));
            }
            if (attribute != null) {
                told.add(new Property(attribute, base, modifiers));
            }
        }
        return told;
    }

    private static int varInt(ByteBuf in) {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int b = in.readByte();
            value |= (b & 0x7F) << shift;
            if (b >= 0) {
                return value;
            }
        }
        throw new IllegalStateException("a number of more than five bytes");
    }
}
