package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.rajozost.anticheat.core.perf.Perf;

/**
 * {@link OutboundBridge} of a modern server, its own class for the same reason as {@link ModernInboundBridge}: the
 * 1.8.8 bridge reads several packets straight from their 1.8 bytes. So far our pings, teleports and the server's keep-alives.
 */
final class ModernOutboundBridge implements PacketListener {

    private final SessionRegistry sessions;

    ModernOutboundBridge(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        long t0 = System.nanoTime();
        try {
            handleSend(event, t0);
        } finally {
            Perf.record(Perf.Section.OUTBOUND, System.nanoTime() - t0);
        }
    }

    private void handleSend(PacketSendEvent event, long now) {
        PacketTypeCommon type = event.getPacketType();
        if (type != PacketType.Play.Server.PING && type != PacketType.Play.Server.KEEP_ALIVE
                && type != PacketType.Play.Server.PLAYER_POSITION_AND_LOOK || event.isCancelled()) {
            return;
        }
        Session session = sessions.get(event.getUser());
        if (session == null) {
            return;
        }
        if (type == PacketType.Play.Server.PING) {
            int id = new WrapperPlayServerPing(event).getId();
            if (ModernInboundBridge.ownPing(id)) {
                session.sink().serverTransaction(now, 0, (short) id, false);
            }
        } else if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            WrapperPlayServerPlayerPositionAndLook to = new WrapperPlayServerPlayerPositionAndLook(event);
            Vector3d motion = to.getDeltaMovement();
            session.sink().serverTeleport(now, to.getTeleportId(), to.getX(), to.getY(), to.getZ(), motion.getX(),
                    motion.getY(), motion.getZ(), to.getYaw(), to.getPitch(), to.getRelativeFlags().getFullMask());
        } else {
            session.sink().serverKeepAlive(now, new WrapperPlayServerKeepAlive(event).getId());
        }
    }
}
