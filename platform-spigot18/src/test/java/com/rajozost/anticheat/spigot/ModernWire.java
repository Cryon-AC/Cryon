package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.injector.ChannelInjector;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.NettyManager;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import io.github.retrooper.packetevents.impl.netty.NettyManagerImpl;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerFishEvent;

/**
 * One connection to a modern server from the bytes up: packets as PacketEvents hands them to the two modern bridges, a
 * session with the checks of {@code CheckRegistry.attachModern}, at times the test chooses.
 */
final class ModernWire {

    /** The packet writer of a client packet: the body after the packet id. */
    interface Body {
        void write(ByteBuf out);
    }

    private static final MethodHandle RECEIVE = handle(ModernInboundBridge.class, "handleReceive",
            PacketReceiveEvent.class, long.class);
    private static final MethodHandle SEND = handle(ModernOutboundBridge.class, "handleSend", PacketSendEvent.class,
            long.class);

    final int serverProtocol;
    final ServerVersion serverVersion;
    final Session session;
    final Engine engine;
    CheckConfig config = CheckConfig.defaults();
    boolean watching;
    boolean validates = true;
    /** What the client is told of others. */
    ShieldSettings shield = ShieldSettings.OFF;
    private final User user;
    private final Player player;
    /** What {@link #receiveListed} and {@link #sendListed} failed to read. */
    final Logger log = Logger.getAnonymousLogger();
    private final FailureLog failures = new FailureLog(log);
    private final EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
    private final ModernInboundBridge inbound;
    private final ModernOutboundBridge outbound;
    private final HitHoldBridge holds;
    /** Bytes of the client's packets, in order: as they came past the checks, and as they got to the server. */
    private List<byte[]> passed;
    private List<byte[]> reached;

    ModernWire(int clientProtocol, int serverProtocol, int self, ViolationSink sink) {
        this(clientProtocol, serverProtocol, self, sink, null);
    }

    /** {@code versions}: who is told of the client's release by a proxy, null for no proxy. */
    ModernWire(int clientProtocol, int serverProtocol, int self, ViolationSink sink, ClientVersions versions) {
        this(clientProtocol, serverProtocol, self, sink, versions, null);
    }

    /** {@code blocks}: the server's, null: what the client sees of them is not followed. */
    ModernWire(int clientProtocol, int serverProtocol, int self, ViolationSink sink, ClientVersions versions,
               PacketBlocks blocks) {
        this.serverProtocol = serverProtocol;
        this.serverVersion = ClientVersion.getById(serverProtocol).toServerVersion();
        Api.install(serverVersion);
        PacketEvents.DECODER_NAME = "pe-decoder"; // the session's HitHold reads it
        this.engine = new Engine(serverProtocol);
        engine.blocks = blocks;
        UUID uuid = new UUID(1L, 2L);
        this.user = new User(channel, ConnectionState.PLAY, ClientVersion.getById(clientProtocol),
                new UserProfile(uuid, "fuzz"));
        this.player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getEntityId")) {
                        return self;
                    }
                    throw new UnsupportedOperationException(method.toString());
                });
        this.session = new Session(user, Protocols.sendsTickEnd(serverProtocol), -1, 0.0F, true, engine);
        if (session.protocol() != clientProtocol) {
            // Newer than PacketEvents knows: ViaVersion on the server tells it (Session.clientProtocol).
            session.settleVersion(clientProtocol, Protocols.name(clientProtocol), "test", true);
        }
        SessionRegistry sessions = new SessionRegistry(null);
        sessions.engine(engine);
        try {
            CheckRegistry.attachModern(session, () -> config, sink, () -> ClientRules.DEFAULTS,
                    new WatchOnly(() -> watching), Occluders.PACKETS_ONLY);
            Field byUser = SessionRegistry.class.getDeclaredField("byUser");
            byUser.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<User, Session> users = (Map<User, Session>) byUser.get(sessions);
            users.put(user, session);
            if (versions != null) {
                versions.onCreate(session);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        RuleSettings rules = new RuleSettings(null, null, () -> { });
        ServerSettings settings = new ServerSettings(null, null, () -> { });
        HitMitigation hits = new HitMitigation(null, rules, settings, new Punisher(rules, settings, null),
                new WatchOnly(() -> watching));
        this.inbound = new ModernInboundBridge(sessions, versions, serverProtocol, failures, hits,
                (name, summary) -> { });
        this.outbound = new ModernOutboundBridge(sessions, serverProtocol,
                new ModernShield(serverProtocol, () -> shield, failures), failures);
        this.holds = new HitHoldBridge(sessions, () -> validates, new WatchOnly(() -> watching));
        session.clientTicks.afterEach(holds::tickDone);
        channel.pipeline().addLast(PacketEvents.DECODER_NAME, new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("server", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object packet) {
                if (reached != null) {
                    reached.add(bytes((ByteBuf) packet));
                }
            }
        });
        introduce();
        session.sink().serverJoinGame(System.nanoTime(), self);
    }

    /** What every client says of itself before it plays ({@code ClientChecks}). */
    private void introduce() {
        receive(PacketType.Play.Client.PLUGIN_MESSAGE, System.nanoTime(), b -> {
            ByteBufHelper.writeVarInt(b, 15);
            b.writeBytes("minecraft:brand".getBytes(StandardCharsets.UTF_8));
            ByteBufHelper.writeVarInt(b, 7);
            b.writeBytes("vanilla".getBytes(StandardCharsets.UTF_8));
        });
        receive(PacketType.Play.Client.CLIENT_SETTINGS, System.nanoTime(), b -> {
            ByteBufHelper.writeVarInt(b, 5);
            b.writeBytes("en_us".getBytes(StandardCharsets.UTF_8));
            b.writeByte(12);
            ByteBufHelper.writeVarInt(b, 0);
            b.writeBoolean(true);
            b.writeByte(0x7F);
            ByteBufHelper.writeVarInt(b, 1);
            b.writeBoolean(false);
            b.writeBoolean(true);
            ByteBufHelper.writeVarInt(b, 0);
        });
    }

    /** Whether the server's release has this packet. */
    boolean has(PacketTypeCommon type) {
        return type.getId(serverVersion.toClientVersion()) >= 0;
    }

    /** A packet from the client, read by the bridge at {@code nanos}; what the bridge throws comes out of here. */
    PacketReceiveEvent receive(PacketTypeCommon type, long nanos, Body body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(serverVersion.toClientVersion()));
        body.write(buf);
        Received event = new Received(channel, user, player, buf);
        if (event.getPacketType() != type) {
            throw new IllegalStateException(event.getPacketType() + " for " + type);
        }
        call(RECEIVE, inbound, event, nanos);
        if (passed != null && !event.isCancelled()) {
            passed.add(bytes(buf));
        }
        holds.onPacketReceive(event);
        if (reached != null && !event.isCancelled()) {
            reached.add(bytes(buf));
        }
        return event;
    }

    /** From now on, what comes past the checks goes into {@code passed}, and what the server gets into {@code reached}. */
    void record(List<byte[]> passed, List<byte[]> reached) {
        this.passed = passed;
        this.reached = reached;
    }

    /** The whole packet, whatever was read of it. */
    private static byte[] bytes(ByteBuf packet) {
        byte[] bytes = new byte[packet.writerIndex()];
        packet.getBytes(0, bytes);
        return bytes;
    }

    /** A packet to the client: written by PacketEvents' own wrapper. */
    void send(PacketWrapper<?> packet, long nanos) {
        send(packet.getPacketTypeData().getPacketType(), nanos, buf -> {
            packet.buffer = buf;
            packet.write();
        }, null);
    }

    /** A packet to the client; {@code before} is another listener that reads the event ahead of the bridge, or null. */
    void send(PacketTypeCommon type, long nanos, Body body, Consumer<PacketSendEvent> before) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(serverVersion.toClientVersion()));
        body.write(buf);
        Sent event = new Sent(channel, user, player, buf);
        if (event.getPacketType() != type) {
            throw new IllegalStateException(event.getPacketType() + " for " + type);
        }
        if (before != null) {
            before.accept(event);
        }
        call(SEND, outbound, event, nanos);
        if (event.hasTasksAfterSend()) {
            for (Runnable task : event.getTasksAfterSend()) {
                task.run();
            }
            channel.runPendingTasks();
        }
    }

    /** The item the client gets instead of the one in the server's packet about a slot; null: the packet is left as it is. */
    ItemStack rewritten(PacketWrapper<?> set, long nanos) {
        PacketSendEvent[] event = new PacketSendEvent[1];
        send(set.getPacketTypeData().getPacketType(), nanos, buf -> {
            set.buffer = buf;
            set.write();
        }, e -> event[0] = e);
        PacketWrapper<?> written = event[0].getLastUsedWrapper();
        if (written != null && !event[0].needsReEncode()) {
            throw new IllegalStateException("changed, and sent as it was");
        }
        return written instanceof WrapperPlayServerSetSlot ? ((WrapperPlayServerSetSlot) written).getItem()
                : written != null ? ((WrapperPlayServerSetPlayerInventory) written).getStack() : null;
    }

    /** What the client gets of this packet, read back from the bytes it would be sent; null: nothing. */
    PacketWrapper<?> told(PacketWrapper<?> packet, long nanos) {
        PacketSendEvent[] event = new PacketSendEvent[1];
        PacketTypeCommon type = packet.getPacketTypeData().getPacketType();
        send(type, nanos, buf -> {
            packet.buffer = buf;
            packet.write();
        }, e -> event[0] = e);
        if (event[0].isCancelled()) {
            return null;
        }
        PacketWrapper<?> read = event[0].getLastUsedWrapper();
        PacketWrapper<?> sent = read != null && event[0].needsReEncode() ? read : packet;
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(serverVersion.toClientVersion()));
        sent.buffer = buf;
        sent.write();
        try {
            PacketWrapper<?> told = packet.getClass().getConstructor(PacketSendEvent.class)
                    .newInstance(new Sent(channel, user, player, buf));
            if (ByteBufHelper.readableBytes(buf) != 0) {
                throw new IllegalStateException(ByteBufHelper.readableBytes(buf) + " bytes left of " + type);
            }
            return told;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** As PacketEvents calls the listener: what the bridge throws is the listener's to handle. */
    void receiveListed(PacketTypeCommon type, Body body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(serverVersion.toClientVersion()));
        body.write(buf);
        inbound.onPacketReceive(new Received(channel, user, player, buf));
    }

    /** {@link #receiveListed} for a packet to the client. */
    void sendListed(PacketTypeCommon type, Body body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(serverVersion.toClientVersion()));
        body.write(buf);
        outbound.onPacketSend(new Sent(channel, user, player, buf));
    }

    private static void call(MethodHandle handle, Object bridge, Object event, long nanos) {
        try {
            handle.invoke(bridge, event, nanos);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    private static MethodHandle handle(Class<?> owner, String name, Class<?>... args) {
        try {
            Method m = owner.getDeclaredMethod(name, args);
            m.setAccessible(true);
            return MethodHandles.lookup().unreflect(m);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final class Received extends PacketReceiveEvent {
        Received(Object channel, User user, Object player, Object buf) {
            super(channel, user, player, buf, true);
            markForReEncode(false); // reEncodeByDefault(false)
        }
    }

    private static final class Sent extends PacketSendEvent {
        Sent(Object channel, User user, Object player, Object buf) {
            super(channel, user, player, buf, true);
        }
    }

    /** The modern engine without a server: the test says what the hands hold. */
    static class Engine implements ServerEngine {
        final int protocol;
        int mainHand;
        /** The spear is one of a plugin that needs no full charge. */
        boolean quickSpear;
        int offHand;
        /** The main inventory's items; null: the same as in the hand. */
        Integer bag;
        int use;
        /** How many a look-alike can take the place of, by slot; null: none. */
        int[] copyable;
        /** What they have of their own. */
        Consumer<ItemStack> own = item -> { };
        int resent;
        PacketBlocks blocks;

        Engine(int protocol) {
            this.protocol = protocol;
        }

        @Override
        public Map<String, double[]> entitySizes() {
            Map<String, double[]> sizes = new HashMap<>();
            sizes.put("minecraft:zombie", new double[]{0.6D, 1.95D});
            sizes.put("minecraft:horse", new double[]{1.4D, 1.6D});
            sizes.put("minecraft:strider", new double[]{0.9D, 1.7D});
            sizes.put("minecraft:pig", new double[]{0.9D, 0.9D});
            sizes.put("minecraft:camel", new double[]{1.7D, 2.375D});
            sizes.put("minecraft:camel_husk", new double[]{1.7D, 2.375D});
            sizes.put("minecraft:happy_ghast", new double[]{4.0D, 4.0D});
            sizes.put("minecraft:nautilus", new double[]{0.875D, 0.95D});
            sizes.put("minecraft:zombie_nautilus", new double[]{0.875D, 0.95D});
            sizes.put("minecraft:boat", new double[]{1.375D, 0.5625D});
            sizes.put("minecraft:oak_boat", new double[]{1.375D, 0.5625D});
            return sizes;
        }

        @Override
        public int protocol() {
            return protocol;
        }

        @Override
        public String describe() {
            return "test";
        }

        @Override
        public Entity hookOut(PlayerFishEvent event) {
            return null;
        }

        @Override
        public TraceCells traceCells() {
            return null;
        }

        @Override
        public boolean fullPlatform() {
            return false;
        }

        @Override
        public PacketWrapper<?> transaction(short id) {
            return new WrapperPlayServerPing(id);
        }

        @Override
        public PacketWrapper<?> canary(short id) {
            return null;
        }

        @Override
        public void send(User user, PacketWrapper<?> packet) {
        }

        @Override
        public int heldItem(Object bukkitPlayer, int heldSlot) {
            return heldItemId(bukkitPlayer, heldSlot) << 16;
        }

        @Override
        public int heldItemId(Object bukkitPlayer, int heldSlot) {
            return heldSlot == SLOT_OFFHAND ? offHand : heldSlot >= 9 && bag != null ? bag : mainHand;
        }

        @Override
        public PacketBlocks blocks() {
            return blocks;
        }

        @Override
        public int copyable(Object bukkitPlayer, int slot, int itemId) {
            return copyable != null && heldItemId(bukkitPlayer, slot) == itemId ? copyable[slot] : 0;
        }

        @Override
        public ItemStack copyableStack(Object bukkitPlayer, int slot, int itemId) {
            int amount = copyable(bukkitPlayer, slot, itemId);
            if (amount == 0) {
                return null;
            }
            ItemStack item = ItemStack.builder().type(itemId == ConnectionEvents.ITEM_TOTEM ? ItemTypes.TOTEM_OF_UNDYING
                    : itemId == ConnectionEvents.ITEM_END_CRYSTAL ? ItemTypes.END_CRYSTAL : ItemTypes.GLOWSTONE)
                    .amount(amount).build();
            own.accept(item);
            return item;
        }

        @Override
        public void resendInventory(Object bukkitPlayer) {
            resent++;
        }

        @Override
        public boolean fullCharge(Object bukkitPlayer, int heldSlot) {
            return mainHand == ConnectionEvents.ITEM_SPEAR && !quickSpear;
        }

        @Override
        public int itemUse(Object bukkitPlayer, int heldSlot) {
            return use;
        }

        @Override
        public boolean plays(User user) {
            return user.getEncoderState() == ConnectionState.PLAY; // as ModernEngine
        }

        @Override
        public int digTarget(ConnectionEvents sink, long now, Player player, int client, int wireSlot, Vector3i p,
                             boolean sure) {
            // As ModernEngine.
            sink.digTarget(now, p.getX(), p.getY(), p.getZ(), -1, Math.max(0, mainHand), 0);
            return -1;
        }
    }

    /** PacketEvents without a server, for one release at a time. */
    static final class Api extends PacketEventsAPI<Object> {
        private static final Api INSTANCE = new Api();
        private final NettyManager netty = new NettyManagerImpl();
        private ServerVersion version;
        /** Where the plugin's own packets go: nowhere, unless a test takes them. */
        static Consumer<PacketWrapper<?>> own = packet -> { };
        /** The same for those written past the bridges ({@code ...Silently}). */
        static Consumer<PacketWrapper<?>> silent = packet -> { };
        private final ProtocolManager protocols = (ProtocolManager) Proxy.newProxyInstance(
                ProtocolManager.class.getClassLoader(), new Class<?>[]{ProtocolManager.class}, (p, m, a) -> {
                    if (m.getName().equals("sendPacket") && a[1] instanceof PacketWrapper) {
                        own.accept((PacketWrapper<?>) a[1]);
                    } else if (m.getName().endsWith("Silently") && a[1] instanceof PacketWrapper) {
                        silent.accept((PacketWrapper<?>) a[1]);
                    }
                    return null;
                });

        static void install(ServerVersion version) {
            INSTANCE.version = version;
            PacketEvents.setAPI(INSTANCE);
        }

        @Override
        public ServerManager getServerManager() {
            return () -> version;
        }

        @Override
        public NettyManager getNettyManager() {
            return netty;
        }

        @Override
        public ProtocolManager getProtocolManager() {
            return protocols;
        }

        @Override
        public void load() {
        }

        @Override
        public boolean isLoaded() {
            return true;
        }

        @Override
        public void init() {
        }

        @Override
        public boolean isInitialized() {
            return true;
        }

        @Override
        public void terminate() {
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public Object getPlugin() {
            return this;
        }

        @Override
        public PlayerManager getPlayerManager() {
            throw new UnsupportedOperationException();
        }

        @Override
        public ChannelInjector getInjector() {
            throw new UnsupportedOperationException();
        }
    }
}
