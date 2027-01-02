package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.Bodies;

/**
 * On a 1.8 server with a 1.9+ client: whether a boat the client may show stood in the way of a tick. The world knows
 * only the server's boats as they are now ({@link TickReader}): one it has just removed still stops the client, and one
 * the client steered is not where the server has it. Network thread.
 */
final class ShownBoats {

    /** The tick went from the last position told, or from where a teleport put it, to where the client says it is. */
    boolean met(PlayerContext player, boolean teleported, double lastX, double lastY, double lastZ) {
        Bodies boats = player.bodies();
        if (boats.size() == 0) {
            return false;
        }
        SelfState self = player.self();
        boolean first = Double.isNaN(lastX);
        double x = teleported ? player.teleportAnswerX() : first ? self.x() : lastX;
        double y = teleported ? player.teleportAnswerY() : first ? self.y() : lastY;
        double z = teleported ? player.teleportAnswerZ() : first ? self.z() : lastZ;
        double h = PlayerPhysics.HALF_WIDTH + TickReader.VEHICLE_REACH;
        return !boats.free(Math.min(x, self.x()) - h, Math.min(y, self.y()) - TickReader.VEHICLE_CONTACT,
                Math.min(z, self.z()) - h, Math.max(x, self.x()) + h,
                Math.max(y, self.y()) + PlayerPhysics.HEIGHT + TickReader.VEHICLE_CONTACT, Math.max(z, self.z()) + h,
                Double.NEGATIVE_INFINITY, player.latency().sentSequence());
    }
}
