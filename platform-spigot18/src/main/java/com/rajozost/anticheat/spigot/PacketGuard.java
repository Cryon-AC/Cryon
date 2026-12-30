package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.UserConnectEvent;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.crasher.UnpackBudget;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.util.ReferenceCountUtil;

/**
 * CrasherH: closes a connection whose packets would keep its network thread, and every other player on it, busy unpacking
 * and reading them. Dropping a packet is too late for that: it is unpacked by then. So each connection gets a handler right
 * after the server has cut its stream into packets, before anything (the server, ViaVersion, PacketEvents) unpacks one, and
 * every packet names its unpacked size in front. From the connection's first packet on, before the login too.
 */
final class PacketGuard implements PacketListener {

    static final String NAME = "cryon-guard";
    private static final String SPLITTER = "splitter";
    private static final String DECOMPRESS = "decompress";

    private final SessionRegistry sessions;
    private final CheckService checks;

    private PacketGuard(SessionRegistry sessions, CheckService checks) {
        this.sessions = sessions;
        this.checks = checks;
    }

    /** From now on every new connection gets its handler; {@link Reloads#end} takes them out. */
    static void start(SessionRegistry sessions, CheckService checks) {
        PacketEvents.getAPI().getEventManager()
                .registerListener(new PacketGuard(sessions, checks), PacketListenerPriority.LOWEST);
    }

    @Override
    public void onUserConnect(UserConnectEvent event) {
        Object channel = event.getUser().getChannel();
        if (channel instanceof Channel) {
            ChannelPipeline pipeline = ((Channel) channel).pipeline();
            if (pipeline.get(SPLITTER) != null && pipeline.get(NAME) == null) {
                pipeline.addAfter(SPLITTER, NAME, new Handler(owner(event.getUser())));
            }
        }
    }

    private Owner owner(User user) {
        return new Owner() {
            @Override
            public CheckSettings settings() {
                return checks.rules().config().get(CheckType.CRASHER_H);
            }

            @Override
            public boolean closes(int size, boolean report) {
                return PacketGuard.this.closes(user, size, report);
            }
        };
    }

    /** The plugin disables. Any thread. */
    static void remove(User user) {
        Object channel = user.getChannel();
        if (!(channel instanceof Channel)) {
            return;
        }
        Channel ch = (Channel) channel;
        try {
            ch.eventLoop().execute(() -> {
                if (ch.pipeline().get(NAME) != null) {
                    ch.pipeline().remove(NAME);
                }
            });
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops): the connection goes with it.
        }
    }

    /** Network thread: a packet over the budget; whether the connection is to be closed for it. */
    private boolean closes(User user, int size, boolean report) {
        Session session = sessions.get(user);
        boolean closes = checks.rules().punishments().mitigate(CheckType.CRASHER_H)
                && (session == null ? checks.watch().allows(WatchOnly.Act.KICK, user.getUUID(), user.getName())
                : checks.watch().allows(WatchOnly.Act.KICK, session));
        CrasherChecks crasher = session == null ? null : session.check(CrasherChecks.class);
        if (crasher != null && (report || closes)) {
            crasher.onOverload(session.context(), "packets that unpack to more than "
                    + (int) (UnpackBudget.RATE / 1024.0D) + " KB a second, this one to " + size + " bytes", closes);
        }
        return closes;
    }

    /** The bytes a packet unpacks to: what it says itself on a connection with compression, else its own. */
    static int unpackedSize(ByteBuf packet, boolean compressed) {
        int own = packet.readableBytes();
        if (!compressed) {
            return own;
        }
        int said = 0;
        for (int i = 0; i < 5 && i < own; i++) {
            byte b = packet.getByte(packet.readerIndex() + i);
            said |= (b & 0x7F) << i * 7;
            if (b >= 0) {
                return Math.max(own, said);
            }
        }
        return own; // not a number: the server refuses it
    }

    /** Whose connection it is, for {@link Handler}. */
    interface Owner {
        CheckSettings settings();

        /** A packet over the budget; whether the connection is to be closed for it. {@code report}: the first in a second. */
        boolean closes(int size, boolean report);
    }

    /** One connection's, on its event loop. */
    static final class Handler extends ChannelInboundHandlerAdapter {

        private final Owner owner;
        private final UnpackBudget budget = new UnpackBudget();
        private boolean compressed;
        private boolean closed;

        Handler(Owner owner) {
            this.owner = owner;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (closed) {
                ReferenceCountUtil.release(msg); // the rest of what was read with the packet that closed it
                return;
            }
            if (msg instanceof ByteBuf && over(ctx, (ByteBuf) msg)) {
                closed = true;
                ReferenceCountUtil.release(msg);
                ctx.close();
                return;
            }
            ctx.fireChannelRead(msg);
        }

        private boolean over(ChannelHandlerContext ctx, ByteBuf packet) {
            CheckSettings settings = owner.settings();
            if (!settings.enabled) {
                return false;
            }
            compressed = compressed || ctx.pipeline().get(DECOMPRESS) != null; // it never goes away again
            int size = unpackedSize(packet, compressed);
            long now = System.nanoTime();
            return !budget.take(now, size, settings.margin) && owner.closes(size, budget.report(now));
        }
    }
}
