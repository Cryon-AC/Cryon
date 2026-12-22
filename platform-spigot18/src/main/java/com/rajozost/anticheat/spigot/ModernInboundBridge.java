package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.event.UserLoginEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPong;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientTeleportConfirm;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.perf.Perf;

/**
 * {@link InboundBridge} of a modern server ({@code docs/design/multi-server-version.md}). Its own class, because the
 * packets differ in kind and layout: a 1.8.8 server never loads it, and {@link InboundBridge} has no branch for it.
 * So far the client's own state, its teleports and its answers to our pings; the rest of the wire table comes with the checks.
 */
final class ModernInboundBridge implements PacketListener {

    private final SessionRegistry sessions;

    ModernInboundBridge(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    @Override
    public void onUserLogin(UserLoginEvent event) {
        InboundBridge.open(sessions, event);
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        sessions.remove(event.getUser());
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        long t0 = System.nanoTime();
        try {
            handleReceive(event, t0);
        } finally {
            Perf.record(Perf.Section.INBOUND, System.nanoTime() - t0);
        }
    }

    private void handleReceive(PacketReceiveEvent event, long now) {
        Session session = sessions.get(event.getUser());
        if (session == null) {
            return;
        }
        PacketTypeCommon type = event.getPacketType();
        ConnectionEvents sink = session.sink();
        if (type == PacketType.Play.Client.PLAYER_FLYING
                || type == PacketType.Play.Client.PLAYER_POSITION
                || type == PacketType.Play.Client.PLAYER_ROTATION
                || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION) {
            if (session.context().selfEntityId() == -1 && event.getPlayer() instanceof org.bukkit.entity.Player) {
                // As in InboundBridge: the login's own task can run after packets already read; the join comes first.
                sink.serverJoinGame(now, ((org.bukkit.entity.Player) event.getPlayer()).getEntityId());
            }
            session.markInWorld();
            session.markFlying(now);
            WrapperPlayClientPlayerFlying flying = new WrapperPlayClientPlayerFlying(event);
            Location loc = flying.getLocation();
            boolean hasPos = flying.hasPositionChanged();
            boolean hasLook = flying.hasRotationChanged();
            sink.clientFlying(now, hasPos, hasPos ? loc.getX() : 0, hasPos ? loc.getY() : 0, hasPos ? loc.getZ() : 0,
                    hasLook, hasLook ? loc.getYaw() : 0F, hasLook ? loc.getPitch() : 0F, flying.isOnGround());
        } else if (type == PacketType.Play.Client.PONG) {
            int id = new WrapperPlayClientPong(event).getId();
            if (ownPing(id)) {
                sink.clientTransaction(now, 0, (short) id, true);
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Client.TELEPORT_CONFIRM) {
            sink.clientTeleportConfirm(now, new WrapperPlayClientTeleportConfirm(event).getTeleportId());
        } else if (type == PacketType.Play.Client.CONFIGURATION_ACK) {
            // The client left the play phase, after its answers to everything before: the server takes it out of the
            // world, and joins it again (a new session) once it is configured.
            sessions.remove(event.getUser());
        } else if (type == PacketType.Play.Client.KEEP_ALIVE) {
            sink.clientKeepAlive(now, new WrapperPlayClientKeepAlive(event).getId());
        }
    }

    /** The ids of {@code ServerEngine.transaction}: -1 .. -32767. Other plugins' pings are not ours to answer for. */
    static boolean ownPing(int id) {
        return id < 0 && id >= -32767;
    }
}
