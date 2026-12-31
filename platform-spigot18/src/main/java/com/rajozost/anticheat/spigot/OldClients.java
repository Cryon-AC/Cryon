package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import io.netty.channel.Channel;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 1.8 clients of a modern server ({@code docs/design/multi-server-version.md}): each is judged by the bridges and the
 * checks of a 1.8.8 server, which read its own side of ViaVersion ({@link ClientWire}). PacketEvents' listeners for the
 * server's side ({@link ModernInboundBridge}, {@link ModernOutboundBridge}) find no session for them.
 */
final class OldClients {

    private final InboundBridge inbound;
    private final OutboundBridge outbound;
    private final HitHoldBridge holds;
    private final FailureLog failures;
    private final WallService walls;
    final VelocityProbe velocityProbe;
    final LastHitService lastHits;

    private final StatusPingProbe statusProbe;
    private volatile boolean stopped;

    /** {@code engine}: {@link ServerEngine#forClient} of a 1.8 client. */
    OldClients(JavaPlugin plugin, ServerEngine engine, SessionRegistry sessions, CheckService checks, HitHoldBridge holds,
               PistonMoveLog pistonMoves, WorldCopies copies, MainTick main, StatusPingProbe statusProbe) {
        FailureLog failures = main.failures();
        this.inbound = new InboundBridge(sessions, checks, failures);
        this.outbound = new OutboundBridge(sessions, new EspShield(sessions, () -> checks.settings().shieldInUse(),
                plugin.getLogger()), pistonMoves, failures);
        inbound.setStatusProbe(statusProbe);
        this.statusProbe = statusProbe;
        this.holds = holds;
        this.failures = failures;
        this.walls = new WallService(plugin, engine, sessions, checks.registry().obstacles(),
                s -> checks.settings().validateHits() && checks.punisher().stops(s), checks.settings()::setbackRules,
                checks.rules()::punishments, main.pool(), failures, pistonMoves, copies, checks.watch());
        this.velocityProbe = new VelocityProbe(plugin, sessions, checks);
        this.lastHits = new LastHitService(plugin, sessions, checks);
        sessions.onLogin(this::loggedIn);
        sessions.onCreate(this::created);
        sessions.onRemove(OldClients::removed);
        walls.start(main);
        velocityProbe.start();
        lastHits.start();
    }

    void stop() {
        stopped = true;
        lastHits.stop();
        walls.stop();
        velocityProbe.stop();
    }

    private void created(Session session) {
        if (!(session.user() instanceof WireUser)) {
            return;
        }
        session.hitHold().through(ClientWire.IN);
        Channel ch = (Channel) session.user().getChannel();
        ch.eventLoop().execute(() -> read((WireUser) session.user())); // not yet after a /reload
    }

    /**
     * Event loop. The client plays from here on and ViaVersion configures it alone: it answers at once, while behind
     * {@code JoinGame} come its first position and everything else the event loop then has to translate.
     */
    private void loggedIn(WireUser user) {
        read(user);
        inbound.loggedIn(user);
        statusProbe.joined(user);
        ((Channel) user.getChannel()).closeFuture().addListener(closed -> {
            inbound.left(user);
            outbound.left(user);
        });
    }

    /** Event loop. */
    private void read(WireUser user) {
        if (user.wire == null && !stopped) {
            user.wire = new ClientWire(user, this::received, outbound::onPacketSend, failures);
            user.wire.add((Channel) user.getChannel());
        }
    }

    /** Also when the plugin disables. */
    private static void removed(Session session) {
        if (!(session.user() instanceof WireUser)) {
            return;
        }
        ClientWire wire = ((WireUser) session.user()).wire;
        if (wire == null) {
            return;
        }
        wire.stop();
        Channel ch = (Channel) session.user().getChannel();
        try {
            ch.eventLoop().execute(() -> wire.remove(ch));
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops): the connection goes with it.
        }
    }

    private void received(PacketReceiveEvent event) {
        inbound.onPacketReceive(event);
        holds.onPacketReceive(event);
    }
}
