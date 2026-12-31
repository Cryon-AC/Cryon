package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.ProtocolPacketEvent;
import com.github.retrooper.packetevents.util.EventCreationUtil;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import java.util.List;
import java.util.function.Consumer;

/**
 * Both ways of a 1.8 client's connection to a modern server on the client's side of ViaVersion: {@link #IN} right in
 * front of its decoder and {@link #OUT} right behind its encoder, where each buffer is one packet of the client's own
 * protocol, not compressed, in the order of the connection. The bridges of a 1.8.8 server read them there, as
 * PacketEvents' events. On the connection's event loop.
 */
final class ClientWire {

    static final String IN = "cryon-wire-in";
    static final String OUT = "cryon-wire-out";

    private final WireUser user;
    private final Consumer<PacketReceiveEvent> received;
    private final Consumer<PacketSendEvent> sent;
    private final FailureLog failures;
    private final In in = new In();
    private final Out out = new Out();
    /** False once the plugin disables: the handlers then only pass packets on until they are removed. */
    private volatile boolean active = true;

    ClientWire(WireUser user, Consumer<PacketReceiveEvent> received, Consumer<PacketSendEvent> sent,
               FailureLog failures) {
        this.user = user;
        this.received = received;
        this.sent = sent;
        this.failures = failures;
    }

    /** Event loop: whether both are in place. */
    boolean add(Channel ch) {
        if (!ViaTaps.add(ch, ViaInputTap.VIA_DECODER, IN, in)) {
            return false;
        }
        if (ViaTaps.add(ch, ViaAttributeTap.VIA_ENCODER, OUT, out)) {
            return true;
        }
        ViaTaps.remove(ch, IN, in);
        return false;
    }

    void stop() {
        active = false;
    }

    /**
     * Event loop: back to the client's side of ViaVersion. From 26.4 on the server turns the compression on after the
     * login, and ViaVersion then moves its handlers behind it and with that past these.
     */
    private void follow(Channel ch) {
        List<String> names = ch.pipeline().names();
        if (active && (names.indexOf(IN) > names.indexOf(ViaInputTap.VIA_DECODER)
                || names.indexOf(OUT) > names.indexOf(ViaAttributeTap.VIA_ENCODER))) {
            remove(ch);
            add(ch);
        }
    }

    /** Event loop. */
    void remove(Channel ch) {
        ViaTaps.remove(ch, IN, in);
        ViaTaps.remove(ch, OUT, out);
    }

    /** What the listeners made of the packet: false if it goes no further. */
    private static boolean kept(ProtocolPacketEvent event, ByteBuf buffer, int start) {
        if (event.isCancelled()) {
            return false;
        }
        PacketWrapper<?> changed = event.needsReEncode() ? event.getLastUsedWrapper() : null;
        if (changed == null) {
            buffer.readerIndex(start);
        } else {
            buffer.clear();
            changed.writeVarInt(event.getPacketId());
            changed.write();
        }
        return true;
    }

    private void failed(String what, Exception e) {
        failures.failed(what, e);
    }

    /** Sharable only so that {@link #follow} may put it in again. */
    @ChannelHandler.Sharable
    private final class In extends ChannelInboundHandlerAdapter {

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object event) {
            ctx.fireUserEventTriggered(event);
            follow(ctx.channel());
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (!active || !(msg instanceof ByteBuf) || !((ByteBuf) msg).isReadable()) {
                ctx.fireChannelRead(msg);
                return;
            }
            ByteBuf frame = (ByteBuf) msg;
            int start = frame.readerIndex();
            boolean on = true;
            try {
                PacketReceiveEvent event = EventCreationUtil.createReceiveEvent(ctx.channel(), user, user.player, frame,
                        false);
                received.accept(event);
                on = kept(event, frame, start);
            } catch (Exception e) {
                failed("Reading a 1.8 client's packet", e);
                frame.readerIndex(start);
            }
            if (on) {
                ctx.fireChannelRead(frame);
            } else {
                frame.release();
            }
        }
    }

    /** Sharable only so that {@link #follow} may put it in again. */
    @ChannelHandler.Sharable
    private final class Out extends ChannelOutboundHandlerAdapter {

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (!active || !(msg instanceof ByteBuf) || !((ByteBuf) msg).isReadable()) {
                ctx.write(msg, promise);
                return;
            }
            ByteBuf packet = (ByteBuf) msg;
            int start = packet.readerIndex();
            PacketSendEvent event = null;
            boolean on = true;
            try {
                event = EventCreationUtil.createSendEvent(ctx.channel(), user, user.player, packet, false);
                sent.accept(event);
                on = kept(event, packet, start);
            } catch (Exception e) {
                failed("Reading a packet to a 1.8 client", e);
                packet.readerIndex(start);
            }
            if (on) {
                ctx.write(packet, promise);
            } else {
                packet.release();
                promise.trySuccess();
            }
            if (event != null && event.hasTasksAfterSend()) {
                event.getTasksAfterSend().forEach(Runnable::run);
            }
        }
    }
}
