package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;

/**
 * One of anti-ESP's stands ({@link NameStands}) of one player for one viewer: mirrors the player's relative moves without allocating. The
 * move is added up and sent once, after the player's packet, with one reused packet object. Viewer's network thread
 * only.
 */
final class NameStand implements Runnable {

    private final User user;
    private final WrapperPlayServerEntityRelativeMove packet;
    private int dx;
    private int dy;
    private int dz;
    /** The packet event this stand's move is queued on; null once sent. */
    private PacketSendEvent scheduledOn;

    NameStand(User user, int standId) {
        this.user = user;
        this.packet = new WrapperPlayServerEntityRelativeMove(standId, 0D, 0D, 0D, false);
    }

    /** Adds a move (1/32) and sends it after {@code event}'s packet. */
    void move(PacketSendEvent event, int x, int y, int z) {
        if (x == 0 && y == 0 && z == 0) {
            return;
        }
        dx += x;
        dy += y;
        dz += z;
        // A queued move whose packet was dropped before sending is carried into this one.
        if (scheduledOn != event) {
            scheduledOn = event;
            event.getTasksAfterSend().add(this);
        }
    }

    /** Up or down (1/32) at once, outside any packet. */
    void moveNow(int y) {
        dy += y;
        run();
    }

    @Override
    public void run() {
        scheduledOn = null;
        // One 1.8 relative move carries at most 127/32 per axis; the player's own packet had the same limit, and a
        // sneak step adds 4/32 at most.
        packet.setDeltaX(clamp(dx) / 32.0D);
        packet.setDeltaY(clamp(dy) / 32.0D);
        packet.setDeltaZ(clamp(dz) / 32.0D);
        dx = 0;
        dy = 0;
        dz = 0;
        user.sendPacketSilently(packet);
    }

    private static int clamp(int v) {
        return Math.max(-128, Math.min(127, v));
    }
}
