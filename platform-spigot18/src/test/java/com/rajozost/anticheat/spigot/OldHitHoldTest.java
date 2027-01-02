package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which hits of a 1.8.9 client a 1.8.8 server gets, when, and that it gets everything else in its order. */
class OldHitHoldTest {

    private static final int TICKS = 3000;

    /** What the server got, in order: the number of each packet of the client, and those that were attacks. */
    private final List<Integer> reached = new ArrayList<>();
    private final List<Integer> attacks = new ArrayList<>();
    private int sent;
    /** Attacks that the server had before the client's next packet. */
    private int atOnce;
    private EmbeddedChannel channel;
    private User user;
    private Session session;
    private HitHoldBridge holds;

    @BeforeEach
    void connect() throws ReflectiveOperationException {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
        PacketEvents.DECODER_NAME = "pe-decoder";
        channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast(PacketEvents.DECODER_NAME, new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("server", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object packet) {
                reached.add(number((ByteBuf) packet));
            }
        });
        user = new User(channel, ConnectionState.PLAY, ClientVersion.V_1_8, new UserProfile(new UUID(1L, 2L), "t"));
        session = new Session(user, false, -1, 0.0F, true, new ModernWire.Engine(Protocols.V1_8));
        session.register(new HitValidator(CheckConfig::defaults));
        session.register(new WallChecks(CheckConfig::defaults, v -> { }));
        SessionRegistry sessions = new SessionRegistry(null);
        Field byUser = SessionRegistry.class.getDeclaredField("byUser");
        byUser.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<User, Session> users = (Map<User, Session>) byUser.get(sessions);
        users.put(user, session);
        holds = new HitHoldBridge(sessions, () -> true, new WatchOnly(() -> false));
    }

    private static int number(ByteBuf packet) {
        return packet.getInt(packet.writerIndex() - 4);
    }

    /** One fight, its packets read by the checks and then by the hold, as {@code InboundBridge} hands them on. */
    private HitHold fight(double reach, double least, long seed) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.seed = seed;
        cfg.ticks = TICKS;
        cfg.reach = reach;
        cfg.minHitDistance = least;
        ConnectionEvents wire = (ConnectionEvents) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    try {
                        method.invoke(session.sink(), args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                    client(method.getName());
                    return null;
                });
        new VanillaCombatSimulation(cfg).run(wire);
        return session.hitHold();
    }

    private void client(String event) {
        if (event.equals("clientAttack")) {
            session.markAttackToHold(session.context().attackSerial());
            attacks.add(sent);
            atOnce += receive(PacketType.Play.Client.INTERACT_ENTITY) ? 1 : 0;
        } else if (event.equals("clientFlying")) {
            receive(PacketType.Play.Client.PLAYER_FLYING);
        } else if (event.equals("clientSwing")) {
            receive(PacketType.Play.Client.ANIMATION);
        } else if (event.equals("clientTransaction")) {
            receive(PacketType.Play.Client.WINDOW_CONFIRMATION);
        }
    }

    /** The next packet of the client; true if it goes on at once. */
    private boolean receive(PacketType.Play.Client type) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(ClientVersion.V_1_8));
        buf.writeInt(sent++);
        Received event = new Received(channel, user, buf);
        holds.onPacketReceive(event);
        if (!event.isCancelled()) {
            reached.add(number(buf));
        }
        return !event.isCancelled();
    }

    @Test
    void honestHitsGetThereInOrderAndHardlyOneWaits() throws ReflectiveOperationException {
        for (long seed = 1; seed <= 4; seed++) {
            connect();
            HitHold hold = fight(3.0D, 0.0D, seed);
            for (int i = 0; i < reached.size(); i++) {
                assertEquals(i, reached.get(i), "seed " + seed);
            }
            assertTrue(reached.size() > TICKS && sent - reached.size() < HitHold.MAX_HELD, reached.size() + " of " + sent);
            assertEquals(0L, hold.refusedReach + hold.refusedHitbox + hold.refusedBacktrack + hold.refusedOverflow);
            assertTrue(attacks.size() > 1000 && atOnce > attacks.size() * 0.8D, atOnce + " of " + attacks.size());
            assertEquals(atOnce, hold.passedAtOnce);
            reached.clear();
            attacks.clear();
            sent = 0;
            atOnce = 0;
        }
    }

    @Test
    void hitsFromTooFarAwayNeverGetThere() {
        HitHold hold = fight(3.6D, 3.2D, 7L);
        assertTrue(hold.refusedReach > 20L, hold.refusedReach + " refused");
        reached.retainAll(attacks);
        assertEquals(0, reached.size());
        assertEquals(0L, hold.passedAtOnce);
    }

    private static final class Received extends PacketReceiveEvent {
        Received(Object channel, User user, Object buf) {
            super(channel, user, null, buf, true);
            markForReEncode(false); // reEncodeByDefault(false)
        }
    }
}
