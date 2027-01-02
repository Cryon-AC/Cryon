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
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowConfirmation;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * What a 1.8.8 server writes to one 1.8.9 client, byte for byte through {@link OutboundBridge}, slot 0 in its hand, and
 * what the client sends through {@link InboundBridge} ({@link #receive}).
 */
final class SlotWire {

    static final long TICK = 50_000_000L;
    static final int SWORD = 276;

    /** The transactions on their way to the client. */
    final ArrayDeque<Short> transactions = new ArrayDeque<>();
    /** Every other packet that went out, in hex, with its id. */
    final List<String> sent = new ArrayList<>();
    final Session session;
    long now = System.nanoTime();
    private final EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
    private final OutboundBridge bridge;
    private final InboundBridge inbound;
    private final User user;
    /** The arrow in the server's inventory is the last, and the bow does not keep it. */
    boolean lastArrow;
    /** What the server's inventory has in the hand. */
    final ModernWire.Engine engine = new ModernWire.Engine(Protocols.V1_8) {
        @Override
        public boolean lastArrow(Object bukkitPlayer, int heldSlot) {
            return lastArrow;
        }

        @Override
        public PacketWrapper<?> transaction(short id) {
            return new WrapperPlayServerWindowConfirmation(0, id, false);
        }
    };

    SlotWire() {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
        user = new User(channel, ConnectionState.PLAY, ClientVersion.V_1_8, new UserProfile(new UUID(1L, 2L), "t")) {
            @Override
            public void sendPacket(PacketWrapper<?> packet) {
                transactions.add(((WrapperPlayServerWindowConfirmation) packet).getActionId());
                write(PacketType.Play.Server.WINDOW_CONFIRMATION, buf -> {
                    packet.buffer = buf;
                    packet.write();
                });
            }

            @Override
            public void writePacket(PacketWrapper<?> packet) {
                write(packet.getPacketTypeData().getPacketType(), buf -> {
                    packet.buffer = buf;
                    packet.write();
                });
            }

            @Override
            public void sendPacket(Object buf) {
                write((ByteBuf) buf);
            }
        };
        session = new Session(user, false, -1, 0.0F, true, engine);
        SessionRegistry sessions = new SessionRegistry(null);
        sessions.engine(engine);
        try {
            Field byUser = SessionRegistry.class.getDeclaredField("byUser");
            byUser.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<User, Session> users = (Map<User, Session>) byUser.get(sessions);
            users.put(user, session);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        Logger logger = Logger.getAnonymousLogger();
        bridge = new OutboundBridge(sessions, new EspShield(sessions, ShieldSettings::defaults, logger),
                new PistonMoveLog(), new FailureLog(logger));
        inbound = new InboundBridge(sessions, null, new FailureLog(logger));
        session.packets.markInWorld();
        session.sink().serverJoinGame(now, 1);
        session.sink().clientHeldItemChange(now, 0);
    }

    /** A packet to the client, read by the bridge, and what the bridge does behind it. */
    void write(PacketTypeCommon type, Consumer<ByteBuf> body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(ClientVersion.V_1_8));
        body.accept(buf);
        write(buf);
    }

    private void write(ByteBuf buf) {
        String hex = ByteBufUtil.hexDump(buf);
        Sent event = new Sent(channel, user, buf);
        bridge.onPacketSend(event);
        if (event.isCancelled()) {
            return;
        }
        if (event.getPacketType() != PacketType.Play.Server.WINDOW_CONFIRMATION) {
            sent.add(hex);
        }
        if (event.hasTasksAfterSend()) {
            event.getTasksAfterSend().forEach(Runnable::run);
            channel.runPendingTasks();
        }
    }

    /** A packet from the client, read by the bridge. True if the server gets it too. */
    boolean receive(PacketTypeCommon type, Consumer<ByteBuf> body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(ClientVersion.V_1_8));
        body.accept(buf);
        Received event = new Received(channel, user, buf);
        inbound.onPacketReceive(event);
        return !event.isCancelled();
    }

    /** {@code S2F} for window 0. */
    void slot(int slot, Consumer<ByteBuf> stack) {
        write(PacketType.Play.Server.SET_SLOT, buf -> stack.accept(buf.writeByte(0).writeShort(slot)));
    }

    /** {@code S30} for window 0, the same stack everywhere. */
    void inventory(Consumer<ByteBuf> stack) {
        write(PacketType.Play.Server.WINDOW_ITEMS, buf -> {
            buf.writeByte(0).writeShort(45);
            for (int slot = 0; slot < 45; slot++) {
                stack.accept(buf);
            }
        });
    }

    /** A diamond sword without NBT. */
    static Consumer<ByteBuf> sword(int damage) {
        return buf -> buf.writeShort(SWORD).writeByte(1).writeShort(damage).writeByte(0);
    }

    /** The client reads everything written so far. */
    void answer() {
        while (!transactions.isEmpty()) {
            session.sink().clientTransaction(now, 0, transactions.poll(), true);
        }
    }

    void clientTick() {
        now += TICK;
        session.sink().clientFlying(now, true, 0.5D, 64.0D, 0.5D, false, 0.0F, 0.0F, true);
    }

    void block() {
        session.sink().traceItemUse(now, ConnectionEvents.USE_BLOCK);
        session.sink().clientBlockPlace(now, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private static final class Received extends PacketReceiveEvent {
        Received(Object channel, User user, Object buf) {
            super(channel, user, null, buf, true);
        }
    }

    private static final class Sent extends PacketSendEvent {
        Sent(Object channel, User user, Object buf) {
            super(channel, user, null, buf, true);
        }
    }
}
