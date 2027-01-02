package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A 1.8 client's packets of its own protocol, read and changed on its side of ViaVersion on a modern server. */
class ClientWireTest {

    private static final PacketTypeCommon TO_CLIENT = PacketType.Play.Server.KEEP_ALIVE;

    private final List<Long> read = new ArrayList<>();
    private final List<Long> written = new ArrayList<>();
    private EmbeddedChannel channel;
    private WireUser user;
    /** What the bridges do with every keep-alive of the server's and the client's. */
    private Consumer<PacketSendEvent> sent = event -> { };
    private Consumer<PacketReceiveEvent> received = event -> { };

    @BeforeEach
    void connect() {
        ModernWire.Api.install(ServerVersion.V_1_21_11);
        channel = new EmbeddedChannel(new ChannelDuplexHandler());
        channel.pipeline().addFirst(ViaAttributeTap.VIA_ENCODER, new ChannelDuplexHandler());
        channel.pipeline().addFirst(ViaInputTap.VIA_DECODER, new MovingDecoder());
        user = new WireUser(new User(channel, ConnectionState.PLAY, ClientVersion.V_1_8,
                new UserProfile(new UUID(1L, 2L), "t")));
        ClientWire wire = new ClientWire(user, event -> {
            read.add(new WrapperPlayClientKeepAlive(event).getId());
            received.accept(event);
        }, event -> {
            written.add(new WrapperPlayServerKeepAlive(event).getId());
            sent.accept(event);
        }, new FailureLog(Logger.getAnonymousLogger()));
        user.wire = wire;
        assertTrue(wire.add(channel));
    }

    /** ViaVersion's handlers: with the compression the decoder moves itself and the encoder to where they are first. */
    private static final class MovingDecoder extends ChannelDuplexHandler {

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object event) {
            ChannelPipeline pipeline = ctx.pipeline();
            pipeline.remove(ViaAttributeTap.VIA_ENCODER);
            pipeline.addFirst(ViaAttributeTap.VIA_ENCODER, new ChannelDuplexHandler());
            pipeline.remove(this);
            pipeline.addFirst(ViaInputTap.VIA_DECODER, new ChannelDuplexHandler());
        }
    }

    private static ByteBuf keepAlive(PacketTypeCommon type, int id) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(ClientVersion.V_1_8));
        ByteBufHelper.writeVarInt(buf, id);
        return buf;
    }

    /** The id of the next keep-alive on its way to the client, or null. */
    private Integer out() {
        ByteBuf buf = channel.readOutbound();
        if (buf == null) {
            return null;
        }
        assertEquals(TO_CLIENT.getId(ClientVersion.V_1_8), ByteBufHelper.readVarInt(buf));
        return ByteBufHelper.readVarInt(buf);
    }

    /** What the bridges send behind a packet leaves behind it, and only {@code sendPacket} is told to them. */
    @Test
    void whatFollowsAPacketLeavesBehindIt() {
        sent = event -> {
            if (written.size() == 1) {
                event.getTasksAfterSend().add(() -> user.sendPacketSilently(keepAlive(TO_CLIENT, 8)));
                event.getTasksAfterSend().add(() -> user.sendPacket(keepAlive(TO_CLIENT, 9)));
            }
        };
        channel.writeOutbound(keepAlive(TO_CLIENT, 7));
        assertEquals(7, out());
        assertEquals(8, out());
        assertEquals(9, out());
        assertNull(out());
        assertEquals(Arrays.asList(7L, 9L), written);
    }

    @Test
    void aCancelledPacketGoesNoFurther() {
        sent = event -> event.setCancelled(true);
        channel.writeOutbound(keepAlive(TO_CLIENT, 7));
        assertNull(out());
        received = event -> event.setCancelled(true);
        channel.writeInbound(keepAlive(PacketType.Play.Client.KEEP_ALIVE, 5));
        assertNull(channel.readInbound());
        received = event -> { };
        channel.writeInbound(keepAlive(PacketType.Play.Client.KEEP_ALIVE, 6));
        ByteBuf on = channel.readInbound();
        assertEquals(keepAlive(PacketType.Play.Client.KEEP_ALIVE, 6), on, "whole, for ViaVersion's decoder");
        assertEquals(Arrays.asList(5L, 6L), read);
    }

    @Test
    void aChangedPacketIsWrittenAnew() {
        sent = event -> {
            new WrapperPlayServerKeepAlive(event).setId(300);
            event.markForReEncode(true);
        };
        channel.writeOutbound(keepAlive(TO_CLIENT, 7));
        assertEquals(300, out());
    }

    /** From 26.4 on, the compression starts after the login. */
    @Test
    void theyStayOnTheClientsSideWhenViaVersionMoves() {
        channel.pipeline().fireUserEventTriggered("compression");
        List<String> names = channel.pipeline().names();
        assertEquals(Arrays.asList(ClientWire.IN, ViaInputTap.VIA_DECODER, ClientWire.OUT, ViaAttributeTap.VIA_ENCODER),
                names.subList(0, 4));
        channel.writeInbound(keepAlive(PacketType.Play.Client.KEEP_ALIVE, 5));
        channel.writeOutbound(keepAlive(TO_CLIENT, 7));
        assertEquals(Arrays.asList(5L), read);
        assertEquals(Arrays.asList(7L), written);
    }
}
